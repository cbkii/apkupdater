"""Source suggestions from existing approved lookups. Never connect to Telegram here."""
import re,time
from common import CONFIG,R,read,save_changed,need

SEEDS=R/"channel-candidates.json"
PILOT=R/"client-pilot.json"
HISTORY=R/"publisher-history.json"


def numeric(v):
    return isinstance(v,str) and re.fullmatch(r"[1-9][0-9]{3,14}",v)


def base():
    return [c for c in CONFIG.get("channels",[]) if not c.get("pilotPkg")]


def seeds():
    return {k:v for k,v in read(SEEDS).items() if numeric(k) and isinstance(v,dict)
            and k not in {str(c["id"]) for c in base()}}


def activate():
    # Nothing in a result, suggestion, config import or old family preference starts a pilot.
    original=base()
    data=read(PILOT)
    key=data.get("id","")
    pkg=data.get("pkg","")
    if key and key in seeds() and CONFIG["apps"].get(pkg,{}).get("terms") and len(original)<80:
        original.append(dict(id=int(key),name=key,source="Other Telegram",
                             title=seeds()[key]["name"][:90],pilotPkg=pkg))
    CONFIG["channels"]=original


def choose(key,pkg):
    if key=="0" and pkg=="stop":
        save_changed(PILOT,{})
    else:
        need(not read(PILOT) and len(base())<80 and key in seeds(),"pilot unavailable")
        need(CONFIG["apps"].get(pkg,{}).get("terms"),"unknown mapping")
        save_changed(PILOT,dict(id=key,pkg=pkg))
    activate()


def record(hits):
    # Retain only deduplicated, attributable coordinates, never captions, file URLs or messages.
    now=int(time.time())
    rows=read(HISTORY)
    for hit in hits:
        if not isinstance(hit,dict):continue
        origin=hit.get("origin","")
        pkg=hit.get("pkg")
        mid=hit.get("originalMid")
        date=hit.get("published",0)
        if (not isinstance(origin,str) or not re.fullmatch(r"tg:[1-9][0-9]{3,14}",origin)
                or not isinstance(pkg,str) or pkg not in CONFIG["apps"] or type(mid)!=int or mid<=0
                or type(date)!=int or not 0<=now-date<180*86400):continue
        ref=origin+":"+str(mid)
        username=hit.get("handle","")
        rows[ref]=dict(id=origin[3:],pkg=pkg,at=date,attachment=bool(hit.get("doc")),
                       handle=username if re.fullmatch(r"[A-Za-z0-9_]{4,40}",username) else "")
    keep=sorted(((k,r) for k,r in rows.items() if 0<=now-r["at"]<180*86400),
                key=lambda kv:-kv[1]["at"])[:500]
    if rows:save_changed(HISTORY,dict(keep))


def suggestions():
    now=int(time.time())
    roots=seeds()
    known={str(c["id"]) for c in base()}
    refs=read(HISTORY)
    def add(pkg,row):
        source=row.get("origin","")
        mid=row.get("originalMid")
        if source.startswith("tg:") and mid:
            refs.setdefault(source+":"+str(mid),dict(id=source[3:],pkg=pkg,at=row.get("published",0),
                                                      attachment=bool(row.get("doc"))))
    for c in CONFIG.get("channels",[]):
        for pkg,row in read(R/("feed-"+str(c["id"])+".json")).get("rows",{}).items():
            add(pkg,row)
    for r in read(R/"post-receipts.json").values():
        add(r.get("pkg"),r.get("row",{}))
    registry=read(R/"channel-names.json")
    rules=read(R/"feedback.json").get("items",{})
    searchable={pkg for pkg,p in CONFIG["apps"].items() if p.get("terms") and
                any(s.startswith("tg:") or s in ("Telegram","Other Telegram") for s in rules.get(pkg,{}).get("sources",[]))}
    # Gaps describe last results only. They cannot confer eligibility or trust.
    found={o["pkg"] for o in read(R/"results.json").values() if o.get("sha") and o.get("stage")=="cached"
           and o["source"] in rules.get(o["pkg"],{}).get("sources",[])
           and o["sha"] not in rules[o["pkg"]].get("skip",[])}
    origins={}
    for row in refs.values():
        k=row["id"]
        if numeric(k) and k not in known and row["pkg"] in searchable and 0<=now-row["at"]<180*86400:
            origins.setdefault(k,[]).append(row)
    output=[]
    for k in dict.fromkeys([*roots,*origins]):
        seed=roots.get(k,{})
        name=registry.get("tg:"+k,{})
        receipts=origins.get(k,[])
        candidates=(set(seed.get("targets",[]))|{v["pkg"] for v in receipts}) & searchable
        output.append(dict(id=k,name=name.get("title") or seed.get("name") or "Publisher "+k,
            handle=name.get("username") or next((r["handle"] for r in receipts if r.get("handle")),seed.get("handle","")),
            reviewed=k in roots,
            hits=len(receipts),files=sum(r["attachment"] for r in receipts),
            last=max((r["at"] for r in receipts),default=0),targets=sorted(candidates),
            gaps=sorted(candidates-found),observed=sorted({r["pkg"] for r in receipts})))
    return sorted(output,key=lambda x:(not x["reviewed"],-x["files"],-x["hits"],-len(x["gaps"]),-x["last"]))[:24]
