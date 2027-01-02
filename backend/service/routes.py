"""Only confirmed APKs count. No URLs, Telegram coordinates or account data on disk."""
from urllib.parse import urlsplit
from collections import Counter
from common import R, read, save, fcntl, time, hashlib
from browser import allowed

FILE = R / "mirror-stats.json"
TTL = 30 * 86400


def domain(host):
    name = host.lower()
    return next((d for d in allowed if name == d or name.endswith("." + d)), "")


def data():
    now = time.time()
    return {k:v for k,v in read(FILE).items() if 0 <= now-v["at"] < TTL}


def route_key(ref,slot):
    return hashlib.sha256((ref+"|"+slot).encode()).hexdigest()


def needs_full_window(ref, order, seconds):
    # Observed free countdowns on this route take about 130 seconds before
    # any bytes arrive. Leave transfer time. An unseen site gets a normal try.
    if seconds>=180:
        return False
    table=data()
    known=[table.get(route_key(ref,"rock:"+str(i)),{}).get("host") for i in order]
    slow={"zdrive.to","zincdrive.com"}
    return bool(known and (known[0] in slow or any(known) and all(h in slow for h in known if h)))


def record(ref, slot, host, result):
    # Sample a release + route once. Retrying one URL never inflates confidence.
    key = route_key(ref,slot)
    with (R/"mirror-stats.lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX)
        entries = data()
        entries[key] = dict(at=int(time.time()), host=domain(host), slot=slot, result=result)
        if len(entries)>600:
            entries = dict(sorted(entries.items(),key=lambda x:x[1]["at"])[-600:])
        save(FILE,entries)


def stats():
    out = {}
    for event in data().values():
        keys = [event["slot"]] if event["slot"].startswith("rock:") else []
        host = event["host"]
        if host:
            keys.extend([host,"."+host.rsplit(".",1)[-1]])
        for key in keys:
            bucket = out.setdefault(key,dict(ok=0,n=0,until=0,reasons=Counter()))
            bucket["reasons"][event["result"]] += 1
            if event["result"] == "incompatible":
                continue
            bucket["ok"] += int(event["result"] == "verified")
            bucket["n"] += 1
            if event["result"] in ("challenge","rate","adblock"):
                bucket["until"] = max(bucket["until"],event["at"]+3600)
    return out


def score(table, key):
    row = table.get(key, {})
    # Two neutral pseudocounts. A suffix is only a weak prior for unseen domains.
    if not row.get("n") and "." in key:
        suffix = table.get("."+key.rsplit(".",1)[-1],{})
        if suffix.get("n",0) >= 3:
            return 0.45 + 0.1*(suffix["ok"]+1)/(suffix["n"]+2)
    return (row.get("ok",0)+1)/(row.get("n",0)+2)


def mirrors(links):
    table = stats()
    def host(u): return domain(urlsplit(u).hostname or "")
    return sorted((u for u in links if table.get(host(u),{}).get("until",0)<=time.time()),
                  key=lambda u: -score(table,host(u)))


def slots(start, tried=(), count=5):
    table = stats()
    # RockMods hides the destination behind numbered controls. Never assume
    # the same slot on another page necessarily redirects to the same site.
    count=max(1,min(5,count))
    remaining=[(start+i)%count for i in range(count)]
    pending=[i for i in remaining if i not in tried]
    return sorted(pending or remaining,key=lambda i:-score(table,f"rock:{i}"))


def reason(result):
    for part, status in (("ad-block","adblock"),("rate limit","rate"),("verification","challenge"),
                         ("challenge","challenge"),("unapproved","redirect"),("digest","digest"),
                         ("package","package"),("missing file","missing"),("time","timeout"),
                         ("incompatible","incompatible"),("invalid","invalid")):
        if part in result.lower():
            return status
    return "unsupported"
