"""Bounded provider adapters. Only a configured, eligible subscription enters here."""

import subprocess as sp, sys, urllib.parse as url
from common import *
import assets, rock, projects


def receipt(o, directory):
    key = hashlib.sha256(json.dumps([o["stamp"], o["url"], o["size"]]).encode()).hexdigest()
    return directory / (key + ".receipt")


def fetch(o, folder=None, limits=None):
    directory = folder or CACHE
    need(not o["sha"] or re.fullmatch("[a-f0-9]{64}",o["sha"]), "invalid digest")
    memo = receipt(o, directory)
    if folder is None:
        import preload
        try:
            hit=preload.claim(o)
        except (OSError,ValueError):
            hit=""
        if hit:
            save(memo, dict(sha=hit))
            return hit
    h = o["sha"]
    key = memo.stem
    known = h or read(memo).get("sha")
    if known and re.fullmatch("[a-f0-9]{64}",known) and (directory / (known + ".apk")).exists():
        candidate=directory/(known+".apk")
        size=None if o.get("edition")=="F-Droid" else o["size"]
        if unchanged(candidate,known,size):
            return known
        if not candidate.is_symlink() and sha256(candidate)==known:
            need(size is None or candidate.stat().st_size==size,"asset size mismatch")
            return known
        need(not candidate.is_symlink(),"invalid cache entry")
        candidate.rename(candidate.with_suffix(f".{time.time_ns()}.invalid"))
    p = directory / ((h or key) + ".part")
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
        str(min(o["size"],limits[0]) if limits else o["size"]),
        "--connect-timeout",
        "7",
        "--max-time",
        "240" if limits else "42",
        "-o",
        str(p),
    ]
    if limits: cmd += ["--limit-rate",str(limits[1])+"K"]
    need(not p.is_symlink(),"invalid partial")
    if h:
        cmd += ["-C", "-"]
    r = sp.run(cmd + [o["url"]], stderr=sp.DEVNULL, timeout=245 if limits else 45)
    if r.returncode in (33, 36, 22) and p.exists():
        os.replace(p, p.with_suffix(".interrupted"))
    need(r.returncode == 0, "interrupted transfer")
    dg = sha256(p)
    if dg != (h or dg) or (p.stat().st_size != o["size"] and o["edition"] != "F-Droid"):
        p.rename(p.with_suffix(".invalid"))
        raise ValueError("digest or size mismatch")
    os.replace(p, directory / (dg + ".apk"))
    save(memo, dict(sha=dg))
    return dg


def github(spec, session):
    a = assets.release(spec, session)
    return a["page"], a["stamp"], a


def listing(p):
    slug = p["rock"]
    need(re.fullmatch("[a-zA-Z0-9_-]+", slug), "slug")
    link = "https://www.rockmods.net/apps/" + slug + "-mod-apk"
    import listings
    data=listings.get(link,2500000,12)
    return dict(
        rock.parse(p, link, data),
        slug=slug,
        sdk=CONFIG.get("sdk", 35), abis=CONFIG.get("abi", []), customVariant="variant" in p,
        variant=p.get("variant", "Normal Version|Universal"),
        abiPattern=p.get("abiPattern", ""),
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
    for line in result.stdout.splitlines():
        if line.startswith("panel "):
            selected,options=json.loads(line[6:])
            item["panel"]=rock.description(item,selected,options)
        if line.startswith("card ") and "panel" in item:
            record=json.loads(line[5:])
            if rock.public_card(record.get("mirror")):
                item["panel"].update(record)
        parts = line.split()
        if len(parts)==2 and parts[0]=="routes" and parts[1].isdigit():
            item["routeCount"] = int(parts[1])
        if len(parts)==2 and parts[0]=="selected" and parts[1].isdigit():
            item["selectedIndex"] = int(parts[1])
        if parts[:1] in (["visit"],["stage"]) and len(parts)>=2 and not item.get("routeHost") and "rockmods.net" not in parts[1]:
            item["routeHost"] = parts[1]
    if result.returncode:
        if result.returncode in (-14,124):
            return "Browser time limit reached"
        if "TimeoutError" in result.stderr:
            return "Mirror or control timed out"
        return "Browser transfer interrupted"
    return result.stdout.splitlines()[-1][:150]


def describe(item,job,seconds):
    """Presentation only. Reuse the browser selection or a recent exact release panel."""
    import listings
    # A different package can display the publisher's own size and label only.
    # Never send its controls to the acquisition browser or probe its mirrors.
    if not item.get("packageListed") and item.get("issue")!="Different package":
        return None
    if not item.get("headline"):  # Older listing adapters
        return None
    key=hashlib.sha256(json.dumps([item["revision"],item["packageListed"],item["sdk"],item["abis"],item["variant"],
        item["customVariant"],item["abiPattern"],item["details"],item["sections"]],sort_keys=True).encode()).hexdigest()
    saved=job.get("panel",{})
    now=int(time.time())
    if item.get("panel"):
        info=item["panel"]
    elif saved.get("key")==key and 0<=now-saved.get("at",0)<21600:
        return saved["data"]
    else:
        info=rock.description(item)
        page=item.get("downloadPage")
        if not page or seconds<7:
            return info
        try:
            body=listings.get(page,1200000,min(8,int(seconds)-4))
            info=rock.download_info(item,body)
        except (ValueError,OSError,sp.SubprocessError,re.error):
            return info
    job["panel"]=dict(key=key,at=now,data=info)
    return info


def public_file_card(path, previous):
    """Read one public redirect and, once per new page, its file metadata.
    No automatic redirect following, authentication, forms or download attempts.
    """
    if not re.fullmatch(r"/file/[A-Za-z0-9_-]{3,240}",path):
        return {}
    curl=["/usr/bin/curl","-q","--proto","=https","--max-time","5","--connect-timeout","3",
          "-fsS","--max-filesize","750000"]
    target=sp.check_output(curl+["-o","/dev/null","-w","%{redirect_url}",
        "https://www.rockmods.net"+path],timeout=7,stderr=sp.DEVNULL).decode("ascii")
    if not rock.public_card(target):
        return {}
    if previous.get("mirror")==target:
        return {k:previous[k] for k in ("mirror","size","sizeSource") if k in previous}
    raw=sp.check_output(curl+["--compressed","-w","%{response_code}",target],
                        timeout=7,stderr=sp.DEVNULL)
    if not raw.endswith(b"200"):
        return {}
    return rock.mirror_details(target,raw[:-3].decode("utf8","replace"))


def retry_panel(item,previous,seconds):
    """Reconcile the exact publisher panel. Never persist one-use paths."""
    import listings
    page=item.get("downloadPage")
    if not page or not item.get("packageListed") or seconds<10:
        return 0
    controls=[]
    body=listings.get(page,1200000,6)
    info=rock.download_info(item,body,controls)
    if not controls:
        return 0
    if len(controls)==1 and seconds>=26:
        try:
            info.update(public_file_card(controls[0],previous))
        except (ValueError,OSError,sp.SubprocessError):
            pass
    item["panel"]=info
    return len(controls)
