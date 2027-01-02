"""Single budget for all Telegram providers, scans and transfers, including manual refresh."""

from common import *
import subprocess, sys

LIMIT = 8
INTERVAL = 1800


def approve(path, now):
    state = read(path)
    need(state.get("suspended"), "no suspension")
    state.update(suspended=False, reviewed=now)
    save(path, state)


def reserve(path, now):
    state = read(path)
    need(not state.get("suspended"), "account suspended pending owner review")
    need(now >= state.get("until", 0), "cooldown")
    used = [stamp for stamp in state.get("used", []) if now - stamp < 86400]
    need(len(used) < LIMIT, "daily Telegram budget")
    state.update(used=used + [now], until=now + 120)
    save(path, state)
    return state


def finish(path, state, result, now):
    error = result.get("error")
    if error == "account warning":
        state["suspended"] = True
    state["last"] = error or "success"
    if error:
        state["until"] = max(state["until"], now + max(3600, int(result.get("seconds", 0))) + 60)
    else:
        state["until"] = now + 30
    save(path, state)


def call(req):
    path = R / "telegram-budget.json"
    with (R / "telegram.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        state = reserve(path, int(time.time()))
        out = CACHE / "document.part"
        result = {"error": "interrupted"}
        try:
            with out.open("wb") as stream:
                task = subprocess.run(
                    CONFIG.get("telegramCommand", [sys.executable, "-IB", str(HERE / "broadcast.py")]),
                    input=json.dumps(
                        dict(req, approved=[c["id"] for c in CONFIG.get("channels", [])])
                    ).encode(),
                    stdout=stream,
                    stderr=subprocess.PIPE,
                    timeout=99,
                )
            if not task.returncode:
                result = json.loads(task.stderr.splitlines()[-1])
        finally:
            finish(path, state, result, int(time.time()))
        need(not result.get("error"), result.get("error", "unavailable"))
        remember(result)
        if result.get("origins"):
            import discovery
            discovery.record(result["origins"])
        if "item" in req:
            need(result.get("sent") and out.stat().st_size == req["item"]["size"], "incomplete")
            dg = sha256(out)
            os.replace(out, CACHE / (dg + ".apk"))
            return dg
        return result


def releases(channel, terms, allow=True):
    name = channel["name"]
    need(re.fullmatch("[A-Za-z0-9_]{4,40}", name) and type(channel["id"]) == int, "invalid channel")
    file = R / ("feed-" + str(channel["id"]) + ".json")
    old = read(file)
    req = dict(channel=name, id=channel["id"], terms=terms)
    matched = old.get("rowTerms",old.get("terms",{}))
    if terms and allow and time.time() - old.get("at", 0) >= INTERVAL:
        # Re-evaluate one ordinary page after upgrading the link classifier.
        # Never add another API call, reset budgets or reuse an old entitlement.
        cursor = old.get("cursor", 0) if old.get("terms") == terms and old.get("linkSchema")==2 else 0
        result = call(dict(req, cursor=cursor))
        # A narrow check cannot discard other matches or advance their cursor.
        # Keep the query scope distinct from the provenance of each retained row.
        retained = {k:v for k,v in old.get("rows",{}).items()
                    if k in matched and (k not in terms or matched[k]==terms[k])
                    and 0<=time.time()-v["edited"]<180*86400}
        found = {k:v for k,v in result["rows"].items() if k in terms}
        matched = {**{k:matched[k] for k in retained}, **{k:terms[k] for k in found}}
        old = dict(
            at=time.time(),
            linkSchema=2,
            terms=terms,
            cursor=result["cursor"],
            rowTerms=matched,
            rows={**retained, **found},
        )
        save(file, old)
    return {
        k: v
        for k, v in old.get("rows", {}).items()
        if k in terms and matched.get(k)==terms[k] and 0 <= time.time() - v["edited"] < 180 * 86400
    }


def document(channel, pkg, p, item):
    key = hashlib.sha256(
        str([channel["id"], item["mid"], item["edited"], item["doc"]]).encode()
    ).hexdigest()
    f = CACHE / (key + ".tg")
    known = read(f).get("sha")
    if known and (CACHE/(known+".apk")).is_file():
        return locate(known).stem
    dg = call(
        dict(channel=channel["name"], id=channel["id"], terms={pkg: p["terms"]}, pkg=pkg, item=item)
    )
    save(f, {"sha": dg})
    return dg


def identity(channel):
    return "tg:" + str(channel["id"])


def display(channel):
    cached = read(R / "channel-names.json").get(identity(channel), {})
    name = cached.get("username", channel["name"] if not channel["name"].isdecimal() else "")
    title = cached.get("title") or channel.get("title") or ""
    return dict(
        key=identity(channel),
        pilotPkg=channel.get("pilotPkg",""),
        fallbackFor=channel.get("fallbackFor",""),
        family=channel["source"],
        title=title,
        username=name,
        name=title or ("@" + name if name else "Channel " + str(channel["id"])),
    )


def directory():
    return [display(c) for c in CONFIG.get("channels", [])]


def remember(result):
    names = read(R / "channel-names.json")
    before = names.copy()
    allowed = {identity(c) for c in CONFIG.get("channels", [])}
    for key, v in result.get("channels", {}).items():
        if key in allowed:
            names[key] = dict(title=v["title"][:90], username=v["username"][:40])
    if names != before:
        save(R / "channel-names.json", names)


def post(channel, mid):
    d = display(channel)
    name = d["username"] or "c/" + str(channel["id"])
    return "https://t.me/" + name + "/" + str(int(mid))


def details(channel, item):
    data = display(channel)
    refs = read(R / "channel-names.json")
    origin = item.get("origin", "")
    original = refs.get(origin, {})
    data.update(
        post=post(channel, item["mid"]),
        published=item.get("published", 0),
        original=(original.get("title") or original.get("username") or origin) if origin else "",
        originalPost=(
            ("https://t.me/c/" + origin[3:] + "/" + str(item["originalMid"]))
            if origin and item.get("originalMid")
            else ""
        ),
        advertised=item.get("advertised", ""),
        advertisedVersion=item.get("advertisedVersion",""),
        build=item.get("build",""),
        architectures=item.get("architectures",[]),
        advertisedSha=item.get("advertisedSha",""),
        advertisedMB=item.get("advertisedMB",""),
        sizeLabel=item.get("sizeLabel",""),
        attachmentBytes=item.get("size",0) if item.get("doc") else 0,
        location="Telegram attachment" if item.get("doc") else item.get("location") or next(iter(item.get("links", [])), ""),
    )
    return data
