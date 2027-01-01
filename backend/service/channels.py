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
                    CONFIG.get(
                        "telegramCommand", [sys.executable, "-IB", str(HERE / "broadcast.py")]
                    ),
                    input=json.dumps(req).encode(),
                    stdout=stream,
                    stderr=subprocess.PIPE,
                    timeout=99,
                )
            if not task.returncode:
                result = json.loads(task.stderr.splitlines()[-1])
        finally:
            finish(path, state, result, int(time.time()))
        need(not result.get("error"), result.get("error", "unavailable"))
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
    if terms and allow and time.time() - old.get("at", 0) >= INTERVAL:
        cursor = old.get("cursor", 0) if old.get("terms") == terms else 0
        result = call(dict(req, cursor=cursor))
        old = dict(
            at=time.time(),
            terms=terms,
            cursor=result["cursor"],
            rows={**(old.get("rows", {}) if cursor else {}), **result["rows"]},
        )
        save(file, old)
    return {
        k: v
        for k, v in old.get("rows", {}).items()
        if k in terms and 0 <= time.time() - v["edited"] < 180 * 86400
    }


def document(channel, pkg, p, item):
    key = hashlib.sha256(
        str([channel["id"], item["mid"], item["edited"], item["doc"]]).encode()
    ).hexdigest()
    f = CACHE / (key + ".tg")
    if read(f).get("sha"):
        return locate(read(f)["sha"]).stem
    dg = call(
        dict(channel=channel["name"], id=channel["id"], terms={pkg: p["terms"]}, pkg=pkg, item=item)
    )
    save(f, {"sha": dg})
    return dg
