"""One low-priority, opt-in prefetch. Never shares a browser or Telegram session."""
import shutil, tempfile, os, time, hashlib, json, fcntl
from common import R, CACHE, CONFIG, read, save, lease, need, target_id, sha256, checkfile, locate, unchanged, save_changed, limits
import protocol, acquisition, projects, metadata, targets, assets, variants, fingerprint

STATE = R/"prefetch.json"


def config():
    cfg = CONFIG.get("prefetch",{})
    defaults = dict(limitMiB=1024, days=3, rateKiB=2048, perFileMiB=320, freshnessHours=24)
    for k,default in defaults.items():
        v = cfg.get(k,default)
        need(type(v) is int and 0 < v <= default*4,"invalid prefetch limit")
        defaults[k] = v
    return defaults


def identity(o):
    return hashlib.sha256(json.dumps([o["url"],o["stamp"],o["size"],o["sha"]]).encode()).hexdigest()


def claim(o):
    # Only the exact current, permitted release can consume prepared bytes.
    saved=read(STATE).get("files",{}).get(identity(o))
    if saved and 0<=time.time()-saved["at"]<config()["days"]*86400:
        sha=saved["sha"]
        f=R/"prepared"/(sha+".apk")
        if f.is_file():
            checkfile(f,sha,saved["size"])
            if o["sha"]: need(o["sha"]==sha,"digest mismatch")
            dest = CACHE/(sha+".apk")
            if dest.exists():
                checkfile(dest, sha, saved["size"])
            else:
                os.replace(f, dest)
            return sha
    return ""


def choices(state, now, opts):
    if not 0 <= now-state.get("at",0) <= opts["freshnessHours"]*3600: return
    if state.get("target")!=target_id(): return
    for pkg,row in state.get("items",{}).items():
        if row.get("behaviour")!="preload" or not row.get("installedName"): continue
        profile=CONFIG["apps"].get(pkg,{})
        for src in row["sources"]:
            if src=="Project" and "project" in profile:
                label=profile.get("projectLabel",profile["project"][0])
                if protocol.permitted(row,src,label):
                    yield pkg,src,label,profile["project"]
            if src in ("Mod asset","Direct asset"):
                for item in profile.get("assets",[]) if src=="Mod asset" else row.get("links",[]):
                    spec=item.get("asset",item)
                    label=item.get("edition",spec["file"])
                    if protocol.permitted(row,src,label,link=assets.check(spec)):
                        yield pkg,src,label,spec


def run():
    with (R/"prefetch.lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        return prepare()


def prepare():
    opts=config()
    root=R/"prepared"
    root.mkdir(mode=0o700,exist_ok=True)
    need(not root.is_symlink() and not root.stat().st_mode&0o077,"private cache")
    now=int(time.time())
    with lease():
        state=read(protocol.POLICY)
        book=read(STATE)
        files=book.setdefault("files",{})
        for key,info in list(files.items()):
            f=root/(info["sha"]+".apk")
            if not f.exists() or now-info["at"]>=opts["days"]*86400:
                del files[key]
                if all(x["sha"]!=info["sha"] for x in files.values()): f.unlink(missing_ok=True)
        attempts=book.setdefault("attempts",{})
        options=list(choices(state,now,opts))
        if not options:
            save_changed(STATE,book)
            return "No recent eligible pre-download rules"
        selected=min(options,key=lambda x:attempts.get(protocol.digest(x),0))
        key=protocol.digest(selected)
        if now-attempts.get(key,0)<3600:return "Recently checked"
        attempts[key]=now
        book["attempts"]={k:t for k,t in attempts.items() if now-t<7*86400}
        save(STATE,book)
    pkg,src,label,spec=selected
    row=state["items"][pkg]
    if src == "Project":
        o = projects.release(pkg, {pkg: spec},row=row) if row.get("releaseRule") else projects.release(pkg, {pkg: spec})
    else:
        o = assets.release(spec, {}, rolling=assets.can_roll(src, spec, row),row=row)
    key=identity(o)
    known = o["sha"] or read(acquisition.receipt(o, CACHE)).get("sha", "")
    if not protocol.permitted(row,src,label,known,o["page"]):return "Excluded"
    if key in files:return "Already cached"
    if known:
        try:
            candidate = locate(known)
            if unchanged(candidate,known) or sha256(candidate) == known:
                return "Already cached"
        except FileNotFoundError:
            pass
    used=sum(f.stat().st_size for f in root.glob("*.apk"))
    limit=min(opts["perFileMiB"]*1048576,opts["limitMiB"]*1048576-used,shutil.disk_usage(root).free-max(2048,limits()["reserveMiB"])*1048576)
    if limit<=0 or (o["edition"]!="F-Droid" and o["size"]>limit):return "Cache or file limit"
    with tempfile.TemporaryDirectory(dir=root) as temp:
        sha=acquisition.fetch(o,folder=type(root)(temp),limits=(limit,opts["rateKiB"]))
        f=type(root)(temp)/(sha+".apk")
        m=metadata.read(f,CONFIG.get("sdk",35))
        need(m["pkg"]==pkg and not targets.mismatch(m,CONFIG),"incompatible")
        if o.get("releaseInfo") and variants.progression(o["releaseInfo"]["version"],m["version"])!=0:return "Manual review required"
        candidate = dict(pkg=pkg, edition=label, sha=sha, source=src, cert=m["cert"],
                         version=m["version"], code=m["code"], verification="signature verified",
                         facts=fingerprint.fingerprint(f) if row.get("installedVariant") else {})
        if variants.classify(row,candidate,protocol.TEST)!="Upgrade":
            return "Manual review required"
        with lease():
            fresh=read(protocol.POLICY)
            need(fresh==state and selected in choices(fresh,time.time(),opts),"policy changed")
            need(protocol.permitted(row,src,label,sha,o["page"]),"excluded")
            # The foreground may have finished while this download was outside the lease.
            if unchanged(CACHE/(sha+".apk"),sha,f.stat().st_size):
                return "Already cached"
            files[key]=dict(sha=sha,size=f.stat().st_size,at=now)
            os.replace(f,root/(sha+".apk"))
            save(STATE,book)
    return "Prepared one verified update"
