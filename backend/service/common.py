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
