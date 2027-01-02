"""Check package-specific RockMods listing pages. A version lead cannot approve an APK."""

import json, sys, time, runpy, html, re
from pathlib import Path
from html.parser import HTMLParser
from urllib.parse import urlsplit, parse_qs, urljoin


class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.apps = []
        self.play = set()
        self.marked = None
        self.store = False
        self.heading = False
        self.head = []
        self.anchors = []

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "script" and a.get("type") == "application/ld+json":
            self.marked = []
        if tag == "h1":
            self.heading = True
        if tag == "a":
            raw = a.get("href") or ""
            if len(raw) > 1400:
                return
            u = urlsplit(raw)
            if (
                u.netloc == "play.google.com"
                and u.scheme == "https"
                and u.path == "/store/apps/details"
            ):
                for name in parse_qs(u.query).get("id", []):
                    if re.fullmatch(r"[a-zA-Z][.\w]{2,102}", name):
                        self.play.add(name)
            if "download/" in raw and len(raw)<225:
                self.anchors.append(raw)

    def handle_endtag(self, tag):
        if tag == "script" and self.marked is not None:
            try:
                o = json.loads("".join(self.marked))
            except (ValueError, RecursionError):
                o = None
            if isinstance(o, dict) and o.get("@type") == "SoftwareApplication":
                self.apps.append(o)
            self.marked = None
        if tag == "h1":
            self.heading = False

    def handle_data(self, txt):
        if self.marked is not None:
            self.marked.append(txt)
        elif self.heading:
            self.head.append(txt)


def parse(profile, link, blob):
    pg = Page()
    pg.feed(blob.decode("utf-8"))
    if len(pg.apps) != 1:
        raise ValueError("Not a unique release")
    j = pg.apps[0]
    if (
        j.get("url", "").rstrip("/") != link
        or "android" not in str(j.get("operatingSystem")).lower()
    ):
        raise ValueError("Listing changed")
    version = str(j.get("softwareVersion", "")).strip()
    if not re.fullmatch(r"[a-zA-Z0-9.()+ _-]{1,52}", version) or not re.search("[0-9]", version):
        raise ValueError("Version missing")
    normal = lambda val: re.sub("[^a-z0-9]", "", val.casefold())
    title = normal(str(j.get("name")))
    if not any(normal(p) in title for p in profile["terms"]):
        raise ValueError("Different product")
    pkg = profile["pkg"]
    issue = "Release needs a file check"
    if pg.play != {pkg}:
        issue = "Different package" if pg.play and pkg not in pg.play else "Package unconfirmed"
    if profile.get("requireEdition") and normal(profile["edition"]) not in title:
        issue = "Different edition"
    loc = urlsplit(link).path.replace("/apps/", "/download/", 1)
    active = [
        part.path.rstrip("/")+"?"+part.query
        for part in (urlsplit(urljoin(link,u)) for u in pg.anchors)
        if part.scheme=="https" and part.netloc=="www.rockmods.net" and not part.fragment
        and part.path in (loc,loc+"/") and parse_qs(part.query,keep_blank_values=True)=={"version":[version]}
    ]
    import hashlib
    revision=hashlib.sha256(json.dumps([title,version,sorted(set(active)),j.get("dateModified"),
                                       j.get("fileSize"),j.get("downloadUrl")],sort_keys=True).encode()).hexdigest()
    return dict(
        revision=revision,
        source="rock",
        edition="RockMods",
        version=version,
        listed=True,
        packageListed=pg.play == {pkg},
        uniquePage=bool(active and len(set(active)) == 1),
        issue=issue,
        link=link,
    )
