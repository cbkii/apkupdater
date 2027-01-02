"""Public, normal browser controls only. Never authenticate or solve a challenge."""

from pathlib import Path
import tempfile
import sys, runpy, os, hashlib, re, json, time, urllib.parse as url, signal
sys.path.insert(0, str(Path(__file__).resolve().parent))
import rock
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
        and u.path in (path,path+"/")
        and rock.version_query(u.query,v)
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


def free_control(node, page=None):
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
            and (not destination or permitted(url.urljoin((page or node.page).url, destination))))


def pending_control(node):
    # An anchor can report is_enabled() even while the publisher is still
    # generating its link. Re-read the controls after the page updates.
    return node.evaluate("""e => e.matches('[aria-disabled=true],.disabled,[disabled]') ||
        getComputedStyle(e).pointerEvents === 'none'""")


def variant(page, item, idx, deadline):
    # Wait for the publisher's enabled controls. Never choose between tied editions.
    stop = min(deadline - 5, time.monotonic() + 45)
    while time.monotonic() < stop:
        if block(page):
            return None, "variant challenge"
        matches = {}
        for el in page.query_selector_all("a:visible,button:visible")[:120]:
            title = " ".join(el.inner_text().split())
            if not re.match(r"(?i)^(?:link [1-5]$|(?:free )?download\b)", title):
                continue
            if not el.is_enabled() or not free_control(el,page) or pending_control(el):
                continue
            if re.fullmatch(r"Link [1-5]", title, re.I):
                lines = el.evaluate('e=>e.parentElement.parentElement.innerText.trim()').splitlines()
                family = lines[0] if lines else ""
                # Some layouts use a generic Download heading. The ABI,
                # edition and size follow on separate lines above Link 1.
                fields=[]
                for line in lines:
                    if re.fullmatch(r"Link [1-5]",line.strip(),re.I): break
                    if line.strip(): fields.append(line.strip())
                text=" ".join(fields[:4])
            else:
                family=None
                text=title
            score=rock.score(item,text,family)
            if score is None:
                continue
            matches.setdefault((score,text), []).append(el)
        if matches:
            top = max(score for score,_ in matches)
            choices = [els for (score,_),els in matches.items() if score == top]
            if len(choices)>1:
                return None, "multiple compatible variants"
            links = choices[0]
            selected=next(text for (score,text) in matches if score==top)
            print("panel",json.dumps([selected[:160],[t[:160] for _,t in list(matches)[:6]]]),flush=True)
            print("routes",len(links),flush=True)
            if item.get("slotOrder"):
                idx = next((s for s in item["slotOrder"] if 0 <= s < len(links)), -1)
                if idx>=0:
                    print("selected",idx,flush=True)
            if not 0 <= idx < len(links):
                return None,"mirror absent"
            return links[idx],""
        page.wait_for_timeout(800)
    return None, "no free compatible control before deadline"


def obstacle(body):
    if re.search(r"(?i)too many requests|rate limit exceeded|download limit reached",body):
        return "rate limit"
    if re.search(r"(?i)(?:disable|turn off|detected|pause).{0,30}ad.?(?:block|filter)|ad.?block(?:er)? (?:detected|enabled)",body):
        return "ad-block prompt"
    if re.search(r"(?i)are you human|verify (?:you|that)|access denied|attention required|checking your browser|robot check|verify to download|complete (?:the )?captcha",body):
        return "owner verification"
    return ""


TIMER = re.compile(
    r"(?i)\b(?:please wait|ready in|available (?:in|after)|generating|download (?:in|starts in|ready in)|countdown|wait(?: for)?|link expires after waiting)"
    r"[^\d\n]{0,22}(\d{1,4}\s*(?:sec(?:ond)?s?|s)\b|(?:\d+:)?\d{1,2}:[0-5]\d\b)"
)


def wait_seconds(body):
    longest=0
    for m in TIMER.finditer(body):
        label=m[1]
        value=0
        for field in re.findall(r"\d+",label):
            value=min(86400,value*60+int(field[:6]))
        longest=max(longest,value)
    return longest


def idle_limit(host, started):
    if started and (host in ("zdrive.to","zincdrive.com") or host.endswith((".zdrive.to",".zincdrive.com"))):
        return 95
    return 30


def countdown(body):
    return wait_seconds(body)>0


def step_key(page, node, label):
    # Query tokens can change on every redraw. Only an actual path change or
    # a new labelled step on this page justifies another click.
    def place(link):
        u=url.urlsplit(link)
        return (u.hostname,u.path.rstrip("/"))
    target=node.evaluate("""e => e.getAttribute('data-url') || e.getAttribute('data-href') ||
        e.getAttribute('formaction') || e.form?.action || e.href || ''""")
    return place(page.url), label.lower(), place(url.urljoin(page.url,target))


def publish(path, directory):
    # Chromium has finished writing its private temporary file. Hash once
    # and promote it by rename on the cache filesystem, never a second copy.
    if path.is_symlink() or not path.is_file() or not 65536 <= path.stat().st_size <= 600*1024**2:
        return "unexpected file"
    with path.open("rb") as stream:
        if stream.read(4)!=b"PK\x03\x04":
            return "unexpected file"
        stream.seek(0)
        sha=hashlib.file_digest(stream,"sha256").hexdigest()
    dst=directory/(sha+".apk")
    if dst.is_symlink() or dst.exists() and not dst.is_file():
        return "unexpected cache entry"
    if dst.exists():
        with dst.open("rb") as previous:
            if hashlib.file_digest(previous,"sha256").hexdigest()==sha:
                return sha
        dst.rename(dst.with_suffix("."+str(time.time_ns())+".invalid"))
    os.replace(path,dst)
    return sha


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
    from playwright.sync_api import sync_playwright, Error
    limit = min(260, max(1, int(item.get("transferLimit", 185))))
    deadline = time.monotonic() + limit
    signal.alarm(min(185, limit))
    with tempfile.TemporaryDirectory(prefix=".incoming-",dir=Path.cwd()) as incoming, sync_playwright() as pw:
        browser = pw.chromium.launch(
            chromium_sandbox=True,
            downloads_path=incoming,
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
            try:
                response=page.goto(item["mirror"],wait_until="domcontentloaded",timeout=25000)
                if response and response.status in (404,410):return "missing file on "+url.urlsplit(item["mirror"]).hostname
                if response and response.status==429:return "rate limit on "+url.urlsplit(item["mirror"]).hostname
            except Error:
                # A direct attachment cancels Chromium navigation. Only the
                # associated download event can turn that into a transfer.
                page.wait_for_timeout(900)
                if not downloads:raise
        else:
            if not address(item["link"]):
                return "unapproved listing"
            page.goto(item["link"], wait_until="domcontentloaded", timeout=25000)
            if block(page):
                return "listing challenge"
            links = [
                a
                for a in page.query_selector_all("a[href*='download/']:visible")[:80]
                if page_link(k,item["version"],a.evaluate("e=>e.href")) and free_control(a,page)
                and not pending_control(a)
            ]
            if not links:
                return "release routing changed"
            links[0].click()
            page.wait_for_url(lambda u: page_link(k, item["version"], u), timeout=15000)
            el, reason = variant(page, item, idx, deadline)
            if reason:
                return reason
            el.click()
        card_seen = False
        acted = set()
        last_host = ""
        last_step = time.monotonic()
        for i in range(196):
            if time.monotonic() >= deadline - 3:
                return "public download wait expired"
            if downloads:
                break
            if ctx.pages: ctx.pages[-1].wait_for_timeout(650 if i<6 else 1000)
            else: return "unapproved redirect • open publisher page"
            if downloads:
                break
            if len(acted)>=6 and i>188:
                break
            active = [p for p in ctx.pages if p in sessions and permitted(p.url)]
            if not active:
                return "unapproved redirect • open publisher page"
            p = active[-1]
            try:
                body = p.locator("body").inner_text(timeout=5000)[:15000]
                host = url.urlsplit(p.url).hostname
                if not i or last_host != host:
                    print("visit",host,flush=True)
                    last_host = host
                    last_step = time.monotonic()
                if re.search(r"(?i)page not found|file (?:was |has been )?(?:removed|deleted|not found)",body):
                    return "missing file on " + host
                if not card_seen and not item.get("mirror") and rock.public_card(p.url):
                    # Read the public file card before stopping at the verification boundary.
                    card = rock.mirror_details(p.url,p.content()[:750000])
                    print("card",json.dumps(card),flush=True)
                    card_seen = "size" in card
                if p.locator('iframe[src*="captcha"],iframe[src*="challenge"],input[type=password],.cf-turnstile').count():
                    return "owner verification on " + host
                reason = obstacle(body)
                if reason:
                    return reason + " on " + host
                seconds=wait_seconds(body)
                if seconds:
                    # Poll slowly during a long visible timer, faster near zero.
                    # Always read the new page and recheck the enabled control.
                    if seconds>=4:
                        p.wait_for_timeout(min(4000, (seconds-2)*1000))
                    continue
                choices = []
                pending = False
                # A countdown can remove or reorder nodes between two Playwright
                # calls. Resolve a single visible element, never a shifting nth index.
                for n in p.query_selector_all("a:visible,button:visible,input[type=submit]:visible")[:120]:
                    label = n.evaluate("""e => e.isConnected && !e.disabled ?
                        (e.value || e.innerText || e.ariaLabel || e.title || '') : ''""")
                    label = " ".join(label.split())
                    if (
                        re.fullmatch(
                            r"(?:start download process|start download|free download|continue to (?:free )?download|proceed to (?:free )?download|get (?:free )?download link|download(?: now| file| apk)?|generate (?:download )?link|create download link(?:\s+(?:size|file size):?\s*[\d.]+\s*[mgk]b)?|click here to download|download via browser|direct download|download to device)(?:\s*\(?[\d.]+\s*[MG]B\)?)?",
                            label,
                            re.I,
                        )
                        and free_control(n,p)
                    ):
                        if pending_control(n):
                            pending = True
                            continue
                        key=step_key(p,n,label)
                        if key not in acted:
                            choices.append((n,label,key))
            except Error as exc:
                if p.is_closed() or any(t in str(exc).lower() for t in (
                        "context was destroyed","not attached","frame was detached","cannot find context")):
                    continue
                raise
            explicit = [x for x in choices if x[1].lower().startswith("free download")]
            if explicit:
                choices = explicit
            if len(choices)==1 and len(acted)<6:
                n,label,key=choices[0]
                print("stage", url.urlsplit(p.url).hostname, len(acted) + 1, flush=True)
                if not n.is_visible() or not n.is_enabled() or pending_control(n) or not free_control(n,p):
                    continue
                if key!=step_key(p,n,label):
                    continue
                acted.add(key)
                last_step = time.monotonic()
                n.click(timeout=min(14000,max(1000,(deadline-time.monotonic())*1000)))
            elif len(choices) > 1:
                return "multiple download targets"
            if (
                # A new page may show no buttons while a free link is being prepared.
                # Count idleness from the last transition, within the original deadline.
                time.monotonic() - last_step > idle_limit(host, bool(acted))
                and not choices
                and not pending
                and not re.search("wait|second|preparing|loading|generating", body, re.I)
            ):
                break
        if not downloads:
            if last_host and "zdrive.to" in last_host and any(
                t[1].lower() == "start download process" for t in acted
            ):
                return "ZincDrive • final download control unavailable • open source and import"
            return "no supported download on " + (last_host or "mirror")
        if len(downloads) != 1 or not permitted(downloads[0].url):
            return "ambiguous transfer"
        x = downloads[0]
        print("stage", url.urlsplit(x.url).hostname, "transfer", flush=True)
        remaining=int(deadline-time.monotonic())
        if remaining<1:
            return "Browser time limit reached"
        signal.alarm(remaining)
        file=Path(x.path())
        if len(downloads)!=1 or file.parent.resolve()!=Path(incoming).resolve():
            return "ambiguous transfer"
        return publish(file,Path.cwd())


if __name__ == "__main__":
    os.umask(0o077)
    item = json.load(sys.stdin)
    def interrupt(sig,frame):
        raise SystemExit(124 if sig==signal.SIGALRM else 143)
    signal.signal(signal.SIGALRM,interrupt)
    signal.signal(signal.SIGTERM,interrupt)
    print(run(item["slug"], item, item["index"]), flush=True)
    signal.alarm(0)
