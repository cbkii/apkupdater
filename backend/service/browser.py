"""Public, normal browser controls only. Never authenticate or solve a challenge."""

from pathlib import Path
import sys, runpy, os, hashlib, re, json, time, urllib.parse as url, signal
from playwright.sync_api import sync_playwright

allowed = (
    "rockmods.net",
    "devuploads.com",
    "zdrive.to",
    "zincdrive.com",
    "frdl.my",
    "mega4upload.net",
    "uploadrar.com",
    "upfilesgo.com",
    "gofile.io",
    "mediafire.com",
)


def permitted(v):
    u = url.urlsplit(v)
    return (
        u.scheme == "https"
        and (u.port in (None, 443) or (u.port == 183 and u.hostname.endswith(".uploadrar.com")))
        and not u.username
        and not u.password
        and any((u.hostname or "") == h or (u.hostname or "").endswith("." + h) for h in allowed)
    )


ROCK = "www.rockmods.net"


def address(v):
    u = url.urlsplit(v)
    if (
        u.scheme != "https"
        or u.netloc not in (ROCK, "rockmods.net", "cdn.rockmods.net")
        or u.username
        or u.password
        or u.fragment
        or len(v) > 2048
    ):
        return False
    return not (
        any(ord(x) < 33 or ord(x) > 126 for x in v) or "\\" in v or ".." in u.path.split("/")
    )


def page_link(k, v, link):
    # Navigate the selected public release page and the version the user could choose.
    if not address(link):
        return False
    path = "/download/" + k + "-mod-apk"
    u = url.urlsplit(link)
    return (
        u.netloc == ROCK
        and u.path == path
        and url.parse_qs(u.query, keep_blank_values=True) == {"version": [v]}
    )


def block(page):
    if page.is_closed():
        return "page closed"
    if not address(page.url):
        return "manual link"
    if page.locator(
        "input[type=password],iframe[src*='captcha'],iframe[src*='challenge'],.cf-turnstile"
    ).count():
        return "owner verification required"
    body = page.locator("body").inner_text(timeout=5000)[:4000]
    if re.search(
        r"(?i)authenticate to|too many requests|verify (?:you|that)|access denied|robot check|attention required|enable javascript and cookies|checking your browser|are you human|disable your ad.?blocker|verify to download",
        body,
    ):
        return "owner verification required"
    return ""


def run(k, item, idx=0):
    limit = min(260, max(1, int(item.get("transferLimit", 185))))
    deadline = time.monotonic() + limit
    signal.alarm(min(185, limit))
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            chromium_sandbox=True,
            headless=True,
            timeout=18000,
            args=["--disable-background-networking", "--disable-sync"],
        )
        ctx = browser.new_context(service_workers="block", accept_downloads=True, permissions=[])
        ctx.set_default_timeout(9000)
        downloads = []
        blocked = []

        def guard(route):
            req = route.request
            if (
                not permitted(req.url)
                or req.resource_type in ("websocket", "media", "image", "font")
                or req.method not in ("GET", "HEAD", "POST")
            ):
                if req.is_navigation_request():
                    blocked.append(url.urlsplit(req.url).hostname)
                route.abort()
            else:
                route.continue_()

        ctx.route("**/*", guard)
        ctx.on("page", lambda p: p.on("download", lambda x: downloads.append(x)))
        page = ctx.new_page()
        if item.get("mirror"):
            if not permitted(item["mirror"]):
                return "unapproved mirror"
            page.goto(item["mirror"], wait_until="domcontentloaded", timeout=25000)
        else:
            page.goto(item["link"], wait_until="domcontentloaded", timeout=25000)
            if block(page):
                return "listing challenge"
            links = [
                a
                for a in page.locator("a[href^='/download/']").all()
                if a.is_visible()
                and page_link(k, item["version"], url.urljoin(page.url, a.get_attribute("href")))
            ]
            if not links:
                return "release routing changed"
            links[0].click()
            page.wait_for_url(lambda u: page_link(k, item["version"], u), timeout=15000)
            page.wait_for_timeout(2200)
            if block(page):
                return "variant challenge"
            matches = []
            for el in page.locator("a,button").all():
                if not el.is_visible() or not el.is_enabled():
                    continue
                t = el.inner_text().strip()
                if re.fullmatch("Link [1-5]", t):
                    family = el.evaluate(
                        'e=>e.parentElement.parentElement.innerText.split("\\n")[0]'
                    )
                    if re.search(item.get("variant", "Normal Version|Universal"), family, re.I):
                        matches.append((el, family + " " + t))
                elif t.startswith("Download") and re.search(
                    item.get("abiPattern", "universal"), t, re.I
                ):
                    matches.append((el, t))
            if idx >= len(matches):
                return "no unique compatible control"
            el, t = matches[idx]
            print(k, "variant", t.replace("\n", " ")[:70], len(matches), flush=True)
            el.click()
        acted = set()
        for i in range(196):
            page.wait_for_timeout(1000)
            if downloads:
                break
            if len(acted) >= 4 and i > 188:
                break
            active = [p for p in ctx.pages if permitted(p.url)]
            if not active:
                return "unapproved redirect • open publisher page"
            p = active[-1]
            body = p.locator("body").inner_text(timeout=5000)[:15000]
            if "Page Not Found" in body:
                return "missing file on " + str(url.urlsplit(p.url).hostname)
            if p.locator(
                'iframe[src*="captcha"],iframe[src*="challenge"],input[type=password],.cf-turnstile'
            ).count() or re.search(
                "are you human|verify (?:you|that)|disable your ad|access denied|attention required|checking your browser|robot check|verify to download|turn off.*ad.block",
                body,
                re.I,
            ):
                return "owner verification on " + str(url.urlsplit(p.url).hostname)
            if "zdrive.to" in p.url and re.search(r"Please wait\s+\d+\s+Seconds", body, re.I):
                continue
            choices = []
            for n in (
                p.locator("a:visible,button:visible,input[type=submit]:visible")
                .filter(has_text=re.compile("download|generate|free|link", re.I))
                .all()[:60]
                if "zdrive.to" in p.url
                else p.locator("a,button,input[type=submit]").all()[:100]
            ):
                if not n.is_visible() or not n.is_enabled():
                    continue
                label = " ".join((n.get_attribute("value") or n.inner_text()).split())
                if (
                    re.fullmatch(
                        r"(?:start download process|start download|free download|download(?: now| file| apk)?|generate (?:download )?link|create download link(?:\s+(?:size|file size):?\s*[\d.]+\s*[mgk]b)?|click here to download|download via browser|direct download|download to device)(?:\s*\(?[\d.]+\s*[MG]B\)?)?",
                        label,
                        re.I,
                    )
                    and (p.url, label) not in acted
                ):
                    choices.append((n, label))
            if len(choices) == 1 and len(acted) < 4:
                n, label = choices[0]
                print("stage", url.urlsplit(p.url).hostname, len(acted) + 1, flush=True)
                acted.add((p.url, label))
                n.click()
            elif len(choices) > 1:
                return "multiple download targets"
            if (
                i > 14
                and not choices
                and not re.search("wait|second|preparing|loading|generating", body, re.I)
            ):
                break
        if not downloads:
            if "zdrive.to" in p.url and any(
                t[1].lower() == "start download process" for t in acted
            ):
                return "ZincDrive • final download control unavailable • open source and import"
            return "no supported download on " + str(url.urlsplit(p.url).hostname)
        if len(downloads) != 1 or not permitted(downloads[0].url):
            return "ambiguous transfer"
        x = downloads[0]
        f = Path.cwd() / (k + ".part")
        print("stage", url.urlsplit(x.url).hostname, 5, flush=True)
        # Only a single permitted download can use the extra transfer time.
        remaining = int(deadline - time.monotonic())
        if remaining < 1:
            return "Browser time limit reached"
        signal.alarm(remaining)
        x.save_as(f)
        if not 65536 <= f.stat().st_size <= 600 * 1024**2 or f.open("rb").read(4) != b"PK\x03\x04":
            return "unexpected file"
        with f.open("rb") as stream:
            sha = hashlib.file_digest(stream, "sha256").hexdigest()
        dst = Path.cwd() / (sha + ".apk")
        if not dst.exists():
            os.replace(f, dst)
        else:
            f.unlink()
        return sha


if __name__ == "__main__":
    os.umask(0o077)
    item = json.load(sys.stdin)
    print(run(item["slug"], item, item["index"]), flush=True)
