"""Bounded provider adapters. Only a configured, eligible subscription enters here."""

import subprocess as sp, sys, urllib.parse as url
from common import *
import assets, rock, projects


def fetch(o):
    h = o["sha"]
    key = hashlib.sha256(json.dumps([o["stamp"], o["url"], o["size"]]).encode()).hexdigest()
    memo = CACHE / (key + ".receipt")
    known = h or read(memo).get("sha")
    if known and (CACHE / (known + ".apk")).exists():
        return locate(known).stem
    p = CACHE / ((h or key) + ".part")
    cmd = [
        "curl",
        "-q",
        "--proto",
        "=https",
        "--proto-redir",
        "=https",
        "--max-redirs",
        "5",
        "-fsSL",
        "--max-filesize",
        str(o["size"]),
        "--connect-timeout",
        "7",
        "--max-time",
        "42",
        "-o",
        str(p),
    ]
    if h:
        cmd += ["-C", "-"]
    r = sp.run(cmd + [o["url"]], stderr=sp.DEVNULL, timeout=45)
    if r.returncode in (33, 36, 22) and p.exists():
        os.replace(p, p.with_suffix(".interrupted"))
    need(r.returncode == 0, "interrupted transfer")
    dg = sha256(p)
    if dg != (h or dg) or (p.stat().st_size != o["size"] and o["edition"] != "F-Droid"):
        p.rename(p.with_suffix(".invalid"))
        raise ValueError("digest or size mismatch")
    os.replace(p, CACHE / (dg + ".apk"))
    save(memo, dict(sha=dg))
    return dg


def github(spec, session):
    a = assets.release(spec, session)
    return a["page"], a["stamp"], a


def listing(p):
    slug = p["rock"]
    need(re.fullmatch("[a-zA-Z0-9_-]+", slug), "slug")
    link = "https://www.rockmods.net/apps/" + slug + "-mod-apk"
    data = sp.check_output(
        [
            "curl",
            "-q",
            "--proto",
            "=https",
            "--max-time",
            "12",
            "-fsS",
            "--max-filesize",
            "2500000",
            link,
        ],
        timeout=15,
        stderr=sp.DEVNULL,
    )
    return dict(
        rock.parse(p, link, data),
        slug=slug,
        sdk=CONFIG.get("sdk", 0),
        variant=p.get("variant", "Normal Version|Universal"),
        abiPattern=p.get(
            "abiPattern", "arm64|universal" if "arm64-v8a" in CONFIG.get("abi", []) else "universal"
        ),
    )


def browser(item, index, elapsed=0):
    # Leave time for static verification inside the 330 second command limit.
    limit = min(260, 285 - int(elapsed))
    if limit < 30:
        return "Browser deferred · refresh this app"
    python = CONFIG.get("browserPython")
    if not python:
        return "Browser unavailable · configure Playwright or open Source and import"
    result = sp.run(
        [python, "-IB", str(HERE / "browser.py")],
        input=json.dumps(dict(item, index=index, transferLimit=limit)),
        text=True,
        cwd=CACHE,
        capture_output=True,
        timeout=limit + 5,
    )
    if result.returncode:
        if result.returncode == -14:
            return "Browser time limit reached"
        if "TimeoutError" in result.stderr:
            return "Mirror or control timed out"
        return "Browser transfer interrupted"
    return result.stdout.splitlines()[-1][:150]
