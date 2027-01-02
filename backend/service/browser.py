"""Public, normal browser controls only. Never authenticate or solve a challenge."""

from pathlib import Path
import sys, runpy, os, hashlib, re, json, time, urllib.parse as url, signal
sys.path.insert(0, str(Path(__file__).resolve().parent))
from free_links import permitted_url, restricted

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
    return permitted_url(v, allowed)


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


def free_control(node):
    # Check the destination as well as the visible label. An app called
    # "Premium" does not disqualify every free control on the page.
    label, destination, declared, group = node.evaluate("""e => {
        const card = e.closest('fieldset, [role=group], [data-plan], [data-tier], .plan, .pricing-card');
        const label = [e.innerText, e.value, e.title, e.ariaLabel, e.className, e.id,
                       e.getAttribute('onclick'), e.getAttribute('data-url'),
                       e.getAttribute('data-href')].filter(Boolean).join(' ');
        const group = card ? [card.getAttribute('data-plan'), card.getAttribute('data-tier'),
             card.getAttribute('aria-label'), card.querySelector('legend,h2,h3,h4')?.innerText].join(' ') : '';
        return [label, e.href || e.getAttribute('formaction') || e.form?.action || '',
                e.getAttribute('aria-disabled'), group];
    }""")
    return (declared != "true" and not restricted(label) and not restricted(group)
            and (not destination or permitted(url.urljoin(node.page.url, destination))))


def variant(page, item, idx, deadline):
    # Wait for a public, enabled control. A countdown is never shortened or skipped.
    stop = min(deadline - 5, time.monotonic() + 45)
    while time.monotonic() < stop:
        if block(page):
            return None, "variant challenge"
        matches = {}
        platforms = {}
        for el in page.locator("a:visible,button:visible").all()[:120]:
            t = " ".join(el.inner_text().split())
            if not re.match(r"(?i)^(?:link [1-5]$|(?:free )?download\b)", t):
                continue
            if not el.is_enabled() or not free_control(el):
                continue
            if re.fullmatch(r"Link [1-5]", t, re.I):
                lines = el.evaluate('e=>e.parentElement.parentElement.innerText.trim()').splitlines()
                family = lines[0]
                android = re.fullmatch(r"Download \(Android (\d+)\+\)",family,re.I)
                if android and item.get("variant") == "Normal Version|Universal":
                    # Pick the highest compatible Android floor, not the first mirror.
                    api = {8:26,9:28,10:29,11:30,12:31,13:33,14:34,15:35,16:36,17:37}.get(int(android[1]))
                    if api and api <= item.get("sdk",0) and len(lines)>1 and re.search(
                        item.get("abiPattern","universal"),lines[1],re.I
                    ):
                        platforms.setdefault(api,{}).setdefault(tuple(lines[:3]),[]).append(el)
                    continue
                if restricted(family) or not re.search(item.get("variant", "Normal Version|Universal"), family, re.I):
                    continue
                matches.setdefault(family, []).append(el)
            elif re.search(item.get("abiPattern", "universal"), t, re.I):
                matches.setdefault(t, []).append(el)
        if platforms:
            matches.update(platforms[max(platforms)])
        if len(matches) > 1:
            return None, "multiple compatible variants"
        if matches:
            links = next(iter(matches.values()))
            return links[idx % len(links)], ""
        page.wait_for_timeout(800)
    return None, "no free compatible control before deadline"


def protect_redirects(ctx, page):
    # Chromium also reports the next request of a 30x chain. Playwright's
    # context route alone can see only its first URL.
    session = ctx.new_cdp_session(page)

    def check(event):
        req = event["request"]
        ok = permitted(req["url"]) and req["method"] in ("GET", "POST", "HEAD")
        args = {"requestId": event["requestId"]}
        if not ok:
            args["errorReason"] = "BlockedByClient"
        session.send("Fetch.continueRequest" if ok else "Fetch.failRequest", args)

    session.on("Fetch.requestPaused", check)
    session.send("Fetch.enable", {"patterns": [{"urlPattern": "*", "requestStage": "Request"}]})
    return session



def run(k, item, idx=0):
    from playwright.sync_api import sync_playwright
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
        sessions = {}

        def guard(route):
            req = route.request
            if (
                not permitted(req.url)
                or req.resource_type in ("websocket", "media", "image", "font")
                or req.method not in ("GET", "HEAD", "POST")
            ):
                route.abort()
            else:
                route.continue_()

        ctx.route("**/*", guard)
        def attach(p):
            sessions[p] = protect_redirects(ctx, p)
            p.on("download", lambda x: downloads.append(x))

        # Playwright can deliver the page event before its CDP subscription
        # has returned. Register the first tab synchronously before navigation.
        page = ctx.new_page()
        attach(page)
        ctx.on("page", lambda p: attach(p) if p != page else None)
        if item.get("mirror"):
            if not permitted(item["mirror"]):
                return "unapproved mirror"
            page.goto(item["mirror"], wait_until="domcontentloaded", timeout=25000)
        else:
            if not address(item["link"]):
                return "unapproved listing"
            page.goto(item["link"], wait_until="domcontentloaded", timeout=25000)
            if block(page):
                return "listing challenge"
            links = [
                a
                for a in page.locator("a[href^='/download/']").all()
                if a.is_visible() and free_control(a)
                and page_link(k, item["version"], url.urljoin(page.url, a.get_attribute("href")))
            ]
            if not links:
                return "release routing changed"
            links[0].click()
            page.wait_for_url(lambda u: page_link(k, item["version"], u), timeout=15000)
            el, reason = variant(page, item, idx, deadline)
            if reason:
                return reason
            el.click()
        acted = set()
        for i in range(196):
            if time.monotonic() >= deadline - 3:
                return "public download wait expired"
            page.wait_for_timeout(1000)
            if downloads:
                break
            if len(acted) >= 4 and i > 188:
                break
            active = [p for p in ctx.pages if p in sessions and permitted(p.url)]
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
            if re.search(r"(?:please wait|ready in|available in|generating)[^0-9\n]{0,15}[1-9]\d*\s*(?:sec|s\b)", body, re.I):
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
                    and free_control(n)
                ):
                    choices.append((n, label))
            explicit = [x for x in choices if x[1].lower().startswith("free download")]
            if explicit:
                choices = explicit
            if len(choices) == 1 and len(acted) < 4:
                n, label = choices[0]
                print("stage", url.urlsplit(p.url).hostname, len(acted) + 1, flush=True)
                acted.add((p.url, label))
                n.click()
            elif len(choices) > 1:
                return "multiple download targets"
            if (
                i > 29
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
        if dst.is_symlink():
            return "unexpected cache entry"
        if dst.exists():
            with dst.open("rb") as previous:
                if hashlib.file_digest(previous, "sha256").hexdigest() == sha:
                    f.unlink()
                    return sha
            dst.rename(dst.with_suffix("." + str(time.time_ns()) + ".invalid"))
        os.replace(f, dst)
        return sha


if __name__ == "__main__":
    os.umask(0o077)
    item = json.load(sys.stdin)
    print(run(item["slug"], item, item["index"]), flush=True)
