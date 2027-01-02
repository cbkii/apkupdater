"""Optional offline Chromium regression. No Telegram or publisher connections."""

import sys, time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "service"))


def main():
    from playwright.sync_api import Error, sync_playwright
    import browser as b

    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            chromium_sandbox=True,
            headless=True,
            args=["--disable-sync", "--disable-background-networking"],
        )
        c = browser.new_context(offline=True, service_workers="block")
        sessions = {}
        c.on("page", lambda p: sessions.setdefault(p, b.protect_redirects(c, p)))
        seen = []

        def handle(r):
            seen.append(r.request.url)
            if r.request.url.endswith("/redirect"):
                return r.fulfill(
                    status=302,
                    headers={"Location": "https://www.rockmods.net/premium"},
                    body="",
                )
            r.fulfill(
                status=200,
                content_type="text/html",
                body="""<!doctype html><h1>Premium edition</h1>
                <button aria-label="VIP">Download universal</button>
                <a href="https://play.google.com/">Download universal</a>
                <button disabled id="free">Free download universal</button>
                <script>setTimeout(()=>document.querySelector('#free').disabled=false,1200)</script>""",
            )

        c.route("**/*", handle)
        p = c.new_page()
        p.set_default_timeout(3000)
        origin = "https://www.rockmods.net"
        p.goto(origin + "/download/test")
        start = time.monotonic()
        el, err = b.variant(p, {}, 0, start + 14)
        assert (
            not err
            and el.get_attribute("id") == "free"
            and time.monotonic() - start > 1
        )
        el,err=b.variant(p,{"slotOrder":[3,2,1,0]},3,time.monotonic()+8)
        assert not err and el.get_attribute("id")=="free"
        print("Delayed free control accepted. VIP and Play excluded.")
        p.set_content("""<a class="disabled" href="#">Free download universal</a>
            <script>setTimeout(() => {
                const a = document.querySelector('a');
                a.classList.remove("disabled");
                a.addEventListener("click", e => {e.preventDefault(); a.innerText="Activated"});
            }, 1300)</script>""")
        anchor = p.locator("a")
        assert anchor.is_enabled() and b.pending_control(anchor)
        el, err = b.variant(p, {}, 0, time.monotonic()+10)
        assert not err and el.get_attribute("href") == "#"
        el.click()
        assert el.inner_text() == "Activated"
        p.set_content('<a href="/download/test" style="pointer-events:none">Download</a>')
        assert b.pending_control(p.locator("a"))
        p.set_content('<a href="/download/test" aria-disabled="true">Download</a>')
        assert b.pending_control(p.locator("a"))
        p.set_content('<a href="/one/phase?ticket=1">Continue to download</a>')
        anchor=p.locator("a")
        first=b.step_key(p,anchor,anchor.inner_text())
        anchor.evaluate("""e=>e.href="/one/phase?ticket=2" """)
        assert b.step_key(p,anchor,anchor.inner_text())==first
        anchor.evaluate("""e=>e.href="/two/phase" """)
        assert b.step_key(p,anchor,anchor.inner_text())!=first
        anchor.evaluate("""e=>e.href="/vip/phase" """)
        assert not b.free_control(anchor,p)
        print("Pending link re-read, subpath progression and restricted targets checked.")
        p.set_content("""<section>Download<br>Universal<br>6.3 MB
            <div><button>Link 1</button><button id="free2">Link 2</button></div></section>""")
        el,err=b.variant(p,{"slotOrder":[3,1,0]},3,time.monotonic()+9)
        assert not err and el.get_attribute("id")=="free2",err
        print("Multi-line variant and available mirror selected.")
        p.set_content("<input type=password><button>Download universal</button>")
        assert b.variant(p, {}, 0, time.monotonic() + 9)[1] == "variant challenge"
        print("Challenge halted.")
        try:
            p.goto(origin + "/redirect", timeout=3200)
        except Error as e:
            assert "ERR_BLOCKED_BY_CLIENT" in str(e), e
        else:
            raise AssertionError("Premium redirect proceeded")
        assert origin + "/premium" not in seen, seen
        c.close()
        browser.close()


if __name__ == "__main__":
    main()
