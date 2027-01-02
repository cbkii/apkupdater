"""Optional, metadata-only GitHub evidence. No general HTTP or shell interface."""
import hashlib, json, re, time, subprocess, urllib.parse
from common import R, CONFIG, read, save, need
import listings

FILE=R/"upstreams-v1.json"
BASE="https://api.github.com/"
def valid(repo):
    return isinstance(repo,str) and bool(re.fullmatch(r"[\w.-]{1,100}/[\w.-]{1,100}",repo,re.ASCII)) and not set(repo.split("/"))&{".",".."}

def query(req):
    need(set(req)=={"pkg","enabled","tracked","repo","exclude","hint","hook","public","installed","signer"},"fields")
    if req["enabled"] is not True or req["tracked"] is not True:
        return dict(schema=2,leads=[],ttl=300,notice="Discovery disabled",requests=0)
    pkg=req["pkg"]
    need(isinstance(pkg,str) and len(pkg)<=220 and re.fullmatch(r"[A-Za-z][\w]*(?:\.[\w]+)+",pkg,re.ASCII),"package")
    need(all(type(req[k])==bool for k in ("hook","public")) and
         all(not req[k] or valid(req[k]) for k in ("repo","hint")),"hints")
    need(type(req["exclude"])==list and len(req["exclude"])<=32 and all(valid(r) for r in req["exclude"]),"exclude")
    need(all(re.fullmatch("[0-9a-f]{64}|",req[k]) for k in ("installed","signer")),"fingerprint")
    app=CONFIG["apps"].get(pkg,{})
    project=(app.get("project") or [""])[0]
    code=hashlib.sha256(json.dumps([req,project],sort_keys=True).encode()).hexdigest()
    db=read(FILE)
    records=db.setdefault("records",{})
    now=int(time.time())
    old=records.get(pkg,{})
    if old.get("key")==code and now<old["until"]:
        return dict(old["answer"],requests=0,ttl=old["until"]-now)
    db["calls"]=[x for x in db.get("calls",[]) if 0<=now-x<3600]
    db["search"]=[x for x in db.get("search",[]) if 0<=now-x<3600]
    calls=0
    def get(path):
        nonlocal calls
        search=path.startswith("search/")
        need(calls<3 and len(db["calls"])<12 and (not search or len(db["search"])<2)
             and now>=db.get("backoff",0),"budget")
        calls+=1
        db["calls"].append(now)
        if search:db["search"].append(now)
        save(FILE,db)
        try:
            return json.loads(listings.get(BASE+path,1600000,5))
        except (OSError,subprocess.SubprocessError,ValueError):
            db["backoff"]=now+3600
            raise
    candidates={}
    deny={x.lower() for x in req["exclude"]}
    def add(r,score,reason,proof=False):
        if valid(r) and r.lower() not in deny:
            if r.lower() not in candidates or score>candidates[r.lower()]["score"]:
                candidates[r.lower()]=dict(repo=r,score=score,reason=reason,verified=proof)
    # Only an exact, previously verified match against the installed APK may auto-link.
    history=read(R/"results.json")
    for item in history.values():
        if not isinstance(item,dict) or item.get("pkg")!=pkg or item.get("source")!="Project":continue
        repo="/".join(item.get("link","").removeprefix("https://github.com/").split("/")[:2])
        if not valid(project) or repo.lower()!=project.lower():continue
        if req["signer"] and item.get("verification")=="signature verified" and item.get("cert")==req["signer"]:
            exact=bool(req["installed"] and item.get("sha")==req["installed"] and item.get("name","").lower().endswith(".apk"))
            add(repo,100 if exact else 85,"Installed APK digest and signer" if exact else "Project APK · matching package and signer",exact)
            if exact and repo.lower() in candidates:candidates[repo.lower()]["filename"]=item["name"][:220]
    add(req["repo"],95,"Your repository choice")
    add(project,72,"Existing server project for this package")
    add(req["hint"],60,"Package source link")
    if req["hook"]:add("Xposed-Modules-Repo/"+pkg,40,"Module catalogue · verify edition")
    if re.fullmatch(r"io\.github\.\w+\.\w+",pkg):
        add("/".join(pkg.split(".")[2:]),30,"Package namespace · unconfirmed")
    note=""
    ttl=86400
    try:
        if not candidates and req["public"] and not deny:
            q=urllib.parse.quote('"'+pkg+'" in:readme')
            for result in get("search/repositories?q="+q+"&per_page=3").get("items",[]):
                if not result.get("archived"):add(result.get("full_name"),15,"Package reference only")
        if candidates and max(x["score"] for x in candidates.values())<100:
            best=max(candidates.values(),key=lambda x:x["score"])
            repo=best["repo"]
            data=get("repos/"+repo)
            if "moved" in data:
                need(re.fullmatch(r"https://api\.github\.com/repositories/[0-9]{1,18}",data["moved"]),"repository address")
                data=get(data["moved"].removeprefix(BASE))
            name=data.get("full_name","")
            need(valid(name),"canonical repository")
            if data.get("archived"):
                note="Archived repository"
                best.update(score=0,reason=note)
            elif name.lower()!=repo.lower():
                note="Repository moved · review mapping"
                candidates.pop(repo.lower())
                add(name,60,"Moved from "+repo)
            elif name.lower() not in deny:
                releases=get("repos/"+name+"/releases?per_page=5")
                files=[a for r in releases if not r.get("draft") for a in r.get("assets",[])
                       if a.get("state")=="uploaded" and a.get("name","").lower().endswith(".apk")]
                if not files:note="No recent APK assets"
                exact=bool(req["installed"] and req["signer"] and
                    any(f.get("digest")=="sha256:"+req["installed"] for f in files))
                best["reason"]+=(" · fork" if data.get("fork") else " · project")+(" · APK assets" if files else " · no recent APK")
                if exact:
                    names={f["name"] for f in files if f.get("digest")=="sha256:"+req["installed"]}
                    if len(names)==1 and len(next(iter(names)))<=220:
                        best.update(score=100,reason="Exact installed APK in release history",verified=True,filename=names.pop())
    except (ValueError,KeyError,TypeError,OSError,subprocess.SubprocessError):
        ttl=3600
        note="Lookup deferred · budget or repository unavailable"
    if not candidates and not note:ttl=21600
    answer=dict(schema=2,leads=sorted(candidates.values(),key=lambda x:-x["score"])[:5],ttl=ttl,notice=note,requests=calls)
    records[pkg]={"key":code,"until":now+ttl,"answer":answer,"choice":req["repo"],"exclude":req["exclude"]}
    db["records"]=dict(sorted(records.items(),key=lambda kv:-kv[1]["until"])[:256])
    save(FILE,db)
    return answer
