"""Private per-account data. No network service or root daemon."""

import contextlib, hashlib, os, fcntl, json, time, re, tempfile
from pathlib import Path

os.umask(0o077)
R = Path(os.environ.get("APKUPDATER_HOME", Path.home() / ".local/share/apkupdater"))
CACHE = R / "cache"
HERE = Path(__file__).resolve().parent


def need(ok, why):
    if not ok:
        raise ValueError(why)


def read(path):
    if not path.exists():
        return {}
    need(not path.is_symlink() and path.stat().st_size < 64 * 1024 * 1024, "invalid state")
    return json.loads(path.read_bytes())


def save(path, obj):
    with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False) as f:
        json.dump(obj, f, sort_keys=True, separators=(",", ":"))
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name, path)


@contextlib.contextmanager
def lease(shared=False):
    with open(R / "lock", "a") as lock:
        fcntl.flock(lock, (fcntl.LOCK_SH if shared else fcntl.LOCK_EX) | fcntl.LOCK_NB)
        need((R / "enabled").is_file(), "service disabled")
        yield


def sha256(f):
    with f.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def checkfile(f, sha, size):
    need(
        f.is_file() and not f.is_symlink() and f.stat().st_size == size and sha256(f) == sha,
        "file changed",
    )


def locate(sha):
    need(re.fullmatch("[0-9a-f]{64}", sha), "digest")
    f = CACHE / (sha + ".apk")
    if not f.is_file() or f.is_symlink():
        raise FileNotFoundError()
    return f


import targets
BASE = read(R / "config.json") or {"apps": {}}
TARGETS = read(R/"targets.json")
CONFIG = targets.apply(dict(BASE), TARGETS)
def activate(device):
    current = dict(BASE)
    if device and not TARGETS.get("active"):
        current.update(targets.profile("android",device["sdk"],device["abi"]))
    CONFIG.pop("sdk",None)
    CONFIG.pop("abi",None)
    CONFIG.update({k:v for k,v in targets.apply(current, TARGETS).items() if k in ("sdk","abi")})

activate(read(R/"feedback.json").get("device"))
def target_id():
    return str(CONFIG.get("sdk",35)) + "/" + ",".join(CONFIG.get("abi",[]))

VERSION = "3.1.17"

def base_limits():
    defaults = dict(freshSeconds=(1800, 0, 1800), reserveMiB=(1536, 512, 32768),
                    browserAttempts=(3, 1, 15), metadataMiB=(32, 1, 256),
                    metadataDays=(7, 1, 30), partialDays=(7, 1, 60))
    cfg=CONFIG.get("limits",{})
    need(isinstance(cfg,dict) and not set(cfg)-defaults.keys(),"unsupported limit")
    result={}
    for name,(default,lo,hi) in defaults.items():
        v=cfg.get(name,default)
        need(type(v) is int and lo<=v<=hi,"invalid limit "+name)
        result[name]=v
    return result


def limits():
    # A client may conserve more resources, never relax host limits.
    result=base_limits()
    overlay=read(R/"client-limits.json")
    for k in ("browserAttempts","reserveMiB","metadataMiB","metadataDays"):
        if k in overlay:
            v=overlay[k]
            need(type(v) is int and 1<=v<=32768,"invalid client limit")
            result[k]=(max if k=="reserveMiB" else min)(result[k],v)
    return result


def save_changed(path,data):
    if not path.exists() or read(path)!=data:
        save(path,data)


def inspection(f,sha,size=None):
    # Metadata reuse only. fetch2 still hashes every file before transmission.
    if not f.is_file() or f.is_symlink() or f.stem!=sha:
        return None
    st=f.stat()
    if size is not None and st.st_size!=size:
        return None
    try:
        entry=read(f.with_suffix(".sdk"+str(int(CONFIG.get("sdk",35)))+".json"))
        meta,fp=entry["meta"],entry["fp"]
        if (entry.get("schema")==4 and entry.get("stamp")==[st.st_size,st.st_mtime_ns,st.st_ctime_ns]
                and fp["sha"]==sha and meta["size"]==st.st_size
                and re.fullmatch("[a-f0-9]{64}",meta["cert"]) and isinstance(meta["names"],dict)
                and {"pkg","code","version","minimum","abi","embedded","schemes","manifest"}<=meta.keys()
                and {"markers","versions"}<=fp.keys()):
            return entry
    except (KeyError,TypeError,ValueError,OSError,AttributeError):
        pass
    return None


def unchanged(f,sha,size=None):
    return inspection(f,sha,size) is not None
