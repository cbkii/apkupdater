#!/usr/bin/python3 -IB
"""On-demand client for an owner-approved, restricted SSH key."""
import os, sys, signal, stat, subprocess, base64, shutil
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import *

VERSION = "3.1.14"


def ready():
    for d in (R, CACHE):
        st = d.lstat()
        need(
            stat.S_ISDIR(st.st_mode) and st.st_uid == os.getuid() and not st.st_mode & 0o077,
            "private directories required",
        )
    need("apps" in CONFIG and isinstance(CONFIG["apps"], dict), "configuration")
    need(
        (R / "config.json").is_file() and not (R / "config.json").stat().st_mode & 0o077,
        "private config required",
    )
    for pkg, p in CONFIG["apps"].items():
        need(
            re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z0-9_]+)+", pkg)
            and pkg == p.get("pkg", pkg),
            "invalid application",
        )
        if "project" in p:
            repo, pattern = p["project"]
            need(
                repo == "F-Droid" or re.fullmatch(r"[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+", repo),
                "invalid project",
            )
            re.compile(pattern)
        for source in p.get("assets", []):
            from assets import check

            check(source["asset"])
            need(source["edition"] and "|" not in source["edition"], "edition")
    import ipaddress
    for field in ("homeLan","homeClient"):
        if CONFIG.get(field):
            ip=ipaddress.IPv4Address(CONFIG[field])
            need(str(ip)==CONFIG[field] and any(ip in ipaddress.ip_network(n) for n in
                 ("192.168.0.0/16","10.0.0.0/8","172.16.0.0/12")), "private LAN IPv4 required")
    limits()
    for ch in CONFIG.get("channels", []):
        need(
            ch["source"] in ("Telegram", "Other Telegram", "RockMods")
            and type(ch["id"]) is int
            and ch["id"] > 0
            and ch.get("fallbackFor", "") in ("", "RockMods"),
            "invalid channel",
        )
    for t in ("aapt", "apksigner", "curl"):
        need(shutil.which(t), "missing " + t)


def main(args):
    if args == ["init"]:
        R.mkdir(mode=0o700, parents=True, exist_ok=True)
        CACHE.mkdir(mode=0o700, exist_ok=True)
        if not (R / "config.json").exists():
            save(R / "config.json", CONFIG)
        ready()
        print("Configuration:", R / "config.json")
        return
    ready()
    if args[:1] == ["target"]:
        with lease():
            data = read(R/"targets.json") or {"profiles":{}}
            if len(args)>=5 and args[1]=="set":
                data["profiles"][args[2]]=targets.profile(args[2],int(args[3]),args[4:])
                data["active"]=args[2]
            elif len(args)==3 and args[1]=="use":
                need(args[2] in data["profiles"],"unknown target")
                data["active"]=args[2]
            elif args==["target","reset"]:
                data.pop("active",None)
            else:
                need(len(args)==1,"target set NAME SDK ABI... | use NAME | reset")
            effective=targets.apply(dict(BASE),data)
            if len(args)>1: save(R/"targets.json",data)
            print(json.dumps(dict(data,sdk=effective.get("sdk",35),abi=effective.get("abi",[]))))
    elif args==["prefetch"]:
        import preload
        print(preload.run())
    elif args==["mirrors"]:
        import routes
        print(json.dumps(routes.stats(),sort_keys=True))
    elif args == ["serve"]:
        signal.alarm(330)
        import resource

        resource.setrlimit(resource.RLIMIT_FSIZE, (700 * 1024**2, 700 * 1024**2))
        from protocol import handle

        handle(os.environ.get("SSH_ORIGINAL_COMMAND", ""), sys.stdout.buffer)
    elif args == ["doctor"]:
        budget = read(R / "telegram-budget.json")
        print(
            json.dumps(
                dict(
                    version=VERSION, target=target_id(),
                    protocol=2,
                    enabled=(R / "enabled").exists(),
                    profiles=len(CONFIG["apps"]),lastCheck=read(R/"last-check.json"),
                    channels=len(CONFIG.get("channels", [])),
                    suspended=budget.get("suspended", False),
                    cooldown=max(0, int(budget.get("until", 0) - time.time())),
                    jobs=len(read(R / "jobs.json")),
                    browser=bool(CONFIG.get("browserPython")),
                )
            )
        )
    elif args == ["resume-telegram", "--owner-reviewed"]:
        with (R / "telegram.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            from channels import approve

            approve(R / "telegram-budget.json", int(time.time()))
            print("Owner review recorded. Existing cooldown and daily limits retained.")
    elif args == ["enable"]:
        (R / "enabled").touch(mode=0o600)
    elif args == ["disable"]:
        with (R / "lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            (R / "enabled").unlink(missing_ok=True)
    elif args == ["pair"]:
        key = sys.stdin.readline(2048).strip().split()
        need(
            len(key) == 2
            and key[0] == "ssh-rsa"
            and re.fullmatch("[A-Za-z0-9+/]{240,1100}={0,2}", key[1]),
            "expected app public key",
        )
        subprocess.run(
            ["ssh-keygen", "-l", "-f", "-"],
            input=" ".join(key).encode(),
            capture_output=True,
            check=True,
        )
        print('restrict,command="/usr/bin/apkupdater-service serve" ' + " ".join(key))
    else:
        raise ValueError("init | enable | disable | doctor | pair | serve")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except BlockingIOError:
        sys.exit(73)
    except Exception as e:
        if sys.argv[1:] != ["serve"]:
            print("Check setup:", str(e)[:160], file=sys.stderr)
        sys.exit(75)
