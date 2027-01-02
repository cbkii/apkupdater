"""Restricted management for an already paired client. No arbitrary configuration or URLs."""
import json, re, time, shutil, base64, hashlib
from common import R, CACHE, CONFIG, VERSION, need, read, save_changed, target_id, base_limits, limits
import channels, routes, discovery

LIMITS = R/"client-limits.json"
ALIASES = R/"client-aliases.json"
FIELDS = ("browserAttempts","reserveMiB","metadataMiB","metadataDays")
WRITE = r"(?:pilot2 [0-9a-f]{64} [0-9]{1,15} [a-zA-Z0-9._]{3,220}|tune2 [0-9a-f]{64}(?: [0-9]{1,5}){4}|alias2 [0-9a-f]{64} [A-Za-z0-9_-]{4,4096})"


def profiles():
    """Apply extra literal Telegram search names only to existing mappings."""
    added=read(ALIASES)
    return {pkg: list(dict.fromkeys(p["terms"]+added.get(pkg,[])))
            for pkg,p in CONFIG["apps"].items() if p.get("terms")}


def revision():
    raw=json.dumps([base_limits(),CONFIG["apps"],discovery.base(),discovery.seeds(),read(discovery.PILOT),read(LIMITS),read(ALIASES)],sort_keys=True)
    return hashlib.sha256(raw.encode()).hexdigest()


def apply(command):
    op,expected,*args=command.split()
    if expected!=revision():
        return "conflict"
    if op=="pilot2":
        discovery.choose(*args)
    elif op=="tune2":
        selected=dict(zip(FIELDS,map(int,args),strict=True))
        caps=base_limits()
        need(caps["reserveMiB"]<=selected["reserveMiB"]<=32768 and
             all(1<=selected[k]<=caps[k] for k in FIELDS if k!="reserveMiB"),"out of range")
        save_changed(LIMITS,{k:v for k,v in selected.items() if v!=caps[k]})
    else:
        raw=args[0]
        data=json.loads(base64.urlsafe_b64decode(raw+"="*(-len(raw)%4)))
        need(isinstance(data,dict) and set(data)=={"pkg","add"},"alias format")
        pkg,values=data["pkg"],data["add"]
        need(isinstance(pkg,str) and pkg in profiles() and isinstance(values,list) and len(values)<=6,"unknown mapping")
        need(all(isinstance(s,str) and re.fullmatch(r"[\w .+()&'-]{3,48}",s) and s.strip()==s
                 and len(re.findall(r"[^\W_]",s))>=3 for s in values),"literal names only")
        aliases=read(ALIASES)
        seen={s.casefold() for s in CONFIG["apps"][pkg]["terms"]}
        extra=[]
        for s in values:
            if s.casefold() not in seen:
                seen.add(s.casefold())
                extra.append(s)
        if extra:aliases[pkg]=extra
        else:aliases.pop(pkg,None)
        save_changed(ALIASES,aliases)
    return "saved"


def usage(folder,pattern):
    sizes=[]
    if folder.is_dir() and not folder.is_symlink():
        for f in folder.glob(pattern):
            try:
                if f.is_file() and not f.is_symlink():
                    sizes.append(f.stat().st_size)
            except FileNotFoundError:
                pass
    return dict(files=len(sizes),bytes=sum(sizes))


def status(health,ack=""):
    state=read(R/"telegram-budget.json")
    now=int(time.time())
    used=[x for x in state.get("used",[]) if now-x<86400]
    next_at=max(state.get("until",0),min(used)+86400 if len(used)>=channels.LIMIT else 0)
    extra=read(ALIASES)
    mappings=[dict(pkg=pkg,terms=p.get("terms",[]),extra=extra.get(pkg,[]),
                   rock=p.get("rock",""),project=p["project"][0] if p.get("project") else "")
              for pkg,p in sorted(CONFIG["apps"].items())]
    return dict(schema=2,pilot=read(discovery.PILOT),suggestions=discovery.suggestions(),
                version=VERSION,revision=revision(),ack=ack,target=target_id(),
                limits=limits(),caps=base_limits(),lastCheck=health,profiles=mappings,
                channels=channels.directory(),suspended=bool(state.get("suspended")),
                used=len(used),budget=channels.LIMIT,cooldown=max(0,int(next_at-now)),
                free=shutil.disk_usage(CACHE).free,cache=usage(CACHE,"*.apk"),
                listings=usage(R/"listings","*.etag"),mirrors=routes.stats())
