"""Metadata selection before transfers. Android still reconciles the verified manifest."""
import datetime, json, re, time
from common import CONFIG, need
import listings, targets, variants

FIELDS={"Title":"title","Tag":"tag","Notes":"notes","Version":"version","Filename":"file",
        "Edition":"edition","Architecture":"abi","Flavour":"flavour"}
OPTIONS={"channel":"Installed","strategy":"Latest compatible","custom":"","sort":"Version","lag":1,
         "branch":"","minimum":"","maximum":"","pin":"","days":0,"deferUntil":0,"filters":[],"fallback":True}

def validate(r):
    need(isinstance(r,dict) and set(r)==set(OPTIONS),"release fields")
    for k,v in r.items():
        need(type(v)==type(OPTIONS[k]) and (not isinstance(v,str) or len(v)<=100),"release rule")
    need(1<=r["lag"]<=30 and 0<=r["days"]<=365 and 0<=r["deferUntil"]<=4102444800,"release range")
    need(r["channel"] in ("Installed","Stable","RC","Alpha","Beta","Nightly","Canary","Custom")
         and (r["channel"]!="Custom" or r["custom"].strip()) and
         r["strategy"] in ("Latest compatible","Publisher latest","Previous release","Previous minor","Lag","Exact version")
         and r["sort"] in ("Version","Publication","Asset date","Source order"),"release rule")
    need(len(r["filters"])<=8,"filters")
    for f in r["filters"]:
        need(set(f)=={"field","text","exclude","regex"} and f["field"] in FIELDS and
             type(f["exclude"])==type(f["regex"])==bool and isinstance(f["text"],str)
             and 0<len(f["text"])<=100,"filter")
        if f["regex"]:
            s=f["text"]
            need(s.isascii() and not re.search(r"[(){}|]|\\[a-z0-9]",s,re.I)
                 and len(re.findall(r"[*?+]",s))<=1,"pattern")
            re.compile(s)

def timestamp(s):
    if not s:return 0
    try:return int(datetime.datetime.fromisoformat(s).timestamp())
    except (ValueError,TypeError):return 0

def parts(s):
    m=variants.NUMBER.search(s[:160])
    return tuple(map(int,m[1].split("."))) if m else ()

def allowed(rule,meta,old,now):
    name=meta["version"]
    track=variants.track(" ".join((name,meta.get("tag",""),meta.get("file",""))))
    channel=rule["channel"]
    if channel=="Custom":
        if rule["custom"].casefold() not in " ".join(meta.get(k,"") for k in ("version","tag","file","title")).casefold():return False
    elif track!=(variants.track(old) if channel=="Installed" else channel.lower()) or meta.get("preview") and track=="stable":return False
    if now<rule["deferUntil"]:return False
    if rule["days"] and (not meta.get("published") or now-max(meta["published"],meta.get("updated",0))<rule["days"]*86400):return False
    if rule["strategy"]=="Publisher latest" and not meta.get("latest"):return False
    if rule["strategy"]=="Exact version" and name.removeprefix("v")!=rule["pin"].removeprefix("v"):return False
    nums=parts(name)
    if not nums:return False
    if rule["branch"] and ".".join(map(str,nums[:len(rule["branch"].split("."))]))!=rule["branch"]:return False
    for bound,sign in [("minimum",-1),("maximum",1)]:
        if rule[bound]:
            b=parts(rule[bound])
            if not b:return False
            n=max(len(b),len(nums))
            if ((nums+(0,)*(n-len(nums))) < (b+(0,)*(n-len(b))) if sign<0 else
                    (nums+(0,)*(n-len(nums))) > (b+(0,)*(n-len(b)))):return False
    for f in rule["filters"]:
        value=meta.get(FIELDS[f["field"]],"")[:2048]
        if not value or bool(re.search(f["text"] if f["regex"] else re.escape(f["text"]),value,re.I))==f["exclude"]:return False
    return True

def version_sort(v):
    seq=re.search(r"(?:alpha|beta|preview|nightly|canary|rc|dev)[ ._-]*(\d+)",v[:160],re.I)
    nums=parts(v)
    while len(nums)>2 and nums[-1]==0:nums=nums[:-1]
    return nums,variants.track(v),int(seq[1]) if seq else 0

def select(row,groups):
    rule=row["releaseRule"]
    validate(rule)
    now=int(time.time())
    old=row.get("installedName","")
    mode=rule["strategy"]
    by={"Version":"version","Asset date":"updated","Publication":"published"}.get(rule["sort"])
    if by:
        def order(group):
            return max((version_sort(m["version"]) if by=="version" else m.get(by,0) for m,_,_ in group),default=() if by=="version" else 0)
        groups=sorted(groups,key=order,reverse=True)
    eligible=[]
    for group in groups:
        matches=[(m,data,s) for m,data,s in group if s is not None and allowed(rule,m,old,now)
                 and variants.progression(old,m["version"])==1 and (not m.get("code") or m["code"]>row["code"])]
        best=max((s for m,d,s in matches),default=None)
        choices=[(m,d) for m,d,s in matches if s==best]
        if len(choices)!=1:
            if not rule["fallback"]:break
            continue
        m,d=choices[0]
        if all(a["version"]!=m["version"] for a,b in eligible):eligible.append((m,d))
    eligible=[(m,d) for m,d in eligible if not any(
        m.get("code") and other.get("code") and (
            m["code"]==other["code"] and m["version"]!=other["version"] or
            m["code"]>other["code"] and variants.progression(other["version"],m["version"])==-1 or
            m["code"]<other["code"] and variants.progression(other["version"],m["version"])==1)
        for other,_ in eligible)]
    if mode=="Previous minor" and eligible:
        head=parts(eligible[0][0]["version"])[:2]
        need(len(head)==2,"No minor branch")
        eligible=[(m,d) for m,d in eligible if len(parts(m["version"]))>=2 and parts(m["version"])[:2]<head]
    index=rule["lag"] if mode=="Lag" else int(mode=="Previous release")
    need(index<len(eligible),"No compatible release under current rules")
    m,d=eligible[index]
    return dict(m,selectedBy=rule),d

def permits(row,offer):
    """Check a cached decision without suppressing manual review of the file."""
    rule=row.get("releaseRule",OPTIONS)
    m=offer.get("releaseInfo") or {}
    if m.get("blocked") or (m.get("selectedBy") and m["selectedBy"]!=rule):return False
    if not m:
        if rule["strategy"] in ("Previous release","Previous minor","Lag"):return False
        label=offer.get("edition","")
        m=dict(version=offer.get("version",""),title=label,edition=label,
               file=label if label.lower().endswith(".apk") else "",
               abi=", ".join((offer.get("facts") or {}).get("abi",[]) or []),
               published=(offer.get("channel") or {}).get("published",0))
    return allowed(rule,m,row.get("installedName",""),int(time.time()))

def github(row,repo,session,choose,tag=""):
    root="https://api.github.com/repos/"+repo+"/releases"
    data=[]
    latest=""
    if tag:
        from assets import segment
        data=[listings.release(root+"/tags/"+segment(tag),session)]
        need(data[0]["tag_name"]==tag,"pin")
    else:
        try:
            latestRow=listings.release(root+"/latest",session)
            latest=latestRow["tag_name"]
        except Exception:
            latestRow=None
        if row["releaseRule"]["strategy"]!="Publisher latest":
            if root not in session:session[root]=json.loads(listings.get(root,listings.MAX,12))
            data=list(session[root][:30])
        if latestRow:
            data=[latestRow if r["tag_name"]==latest else r for r in data]
            if not any(x["tag_name"]==latest for x in data):data.append(latestRow)
    groups=[]
    for rel in data:
        if rel.get("draft"):continue
        ref=rel["tag_name"]
        group=[]
        for a in choose(rel["assets"]):
            name=a["name"]
            m=dict(tag=ref,title=(rel.get("name") or "")[:240],notes=(rel.get("body") or "")[:2048],
                   file=name,version=ref,published=timestamp(rel.get("published_at")),updated=timestamp(a.get("updated_at")),
                   latest=ref==latest,preview=bool(rel.get("prerelease")),abi=", ".join(sorted(targets.tags(name))),
                   edition=name,flavour=name)
            pattern=r"(?i)(?<![a-z0-9])v?\d+(?:\.\d+)+(?:[-_. ]?(?:alpha|beta|rc|nightly|canary|dev|preview)[.-]?\d*)?"
            v=re.search(pattern,name)
            tag_version=re.search(pattern,ref)
            if v and tag_version and parts(v[0])!=parts(tag_version[0]):continue
            if tag_version and variants.track(ref)=="stable":m["version"]=tag_version[0]
            elif not tag_version and v:m["version"]=v[0]
            elif not parts(ref):continue
            group.append((m,(rel,a),targets.rank(name,CONFIG.get("abi",[]),CONFIG.get("sdk",35))))
        if not group:
            # Retain an unselectable newest release so fallback=False fails closed.
            group.append((dict(version=ref,published=timestamp(rel.get("published_at")),
                               updated=max((timestamp(a.get("updated_at")) for a in rel["assets"]),default=0)),None,None))
        groups.append(group)
    meta,(release,apk)=select(row,groups)
    return meta,release,apk
