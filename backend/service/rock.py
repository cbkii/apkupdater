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
        self.capture=None
        self.lines=[]
        self.blocks={}
        self.features=False
        self.section=""
        self.published=""

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "script" and a.get("type") == "application/ld+json":
            self.marked = []
        if tag=="h1":
            self.heading=True
        if tag in ("h2","p","li","span") and not self.capture:
            self.capture=tag
            self.lines=[]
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
        if tag==self.capture:
            text=clean("".join(self.lines))
            self.capture=None
            if tag=="h2":
                self.features=text.casefold()=="mod features"
                self.section=""
            elif tag=="span" and self.head and not self.published and re.fullmatch(
                    r"(?:January|February|March|April|May|June|July|August|September|October|November|December) \d{1,2}, 20\d\d",text):
                self.published=text
            elif self.features:
                if tag=="p" and (m:=MOD.fullmatch(text)):
                    self.section=m[1]
                    self.blocks[self.section]=[]
                elif self.section and tag=="li" and len(self.blocks[self.section])<64:
                    self.blocks[self.section].append(text.lstrip("●•◉►★➡ -"))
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
        elif self.capture:
            self.lines.append(txt)
        elif self.heading:
            self.head.append(txt)


def version_query(query,version):
    # Some links include an encoded trailing space from the publisher's version field.
    # Keep the actual link, require exactly one parameter, and never match a prefix.
    fields=parse_qs(query,keep_blank_values=True)
    return list(fields)==["version"] and len(fields["version"])==1 and fields["version"][0].strip(" ")==version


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
    if pg.play == {pkg} and profile.get("requireEdition") and normal(profile["edition"]) not in title:
        issue = "Different edition"
    loc = urlsplit(link).path.replace("/apps/", "/download/", 1)
    active = [
        part.path.rstrip("/")+"?"+part.query
        for part in (urlsplit(urljoin(link,u)) for u in pg.anchors)
        if part.scheme=="https" and part.netloc=="www.rockmods.net" and not part.fragment
        and part.path in (loc,loc+"/") and version_query(part.query,version)
    ]
    import hashlib
    revision=hashlib.sha256(json.dumps([title,version,sorted(set(active)),j.get("dateModified"),
                                       j.get("fileSize"),j.get("downloadUrl")],sort_keys=True).encode()).hexdigest()
    headline=clean(str(j["name"]))
    tags=re.findall(r"\(([^()]{1,48})\)",headline)
    details={}
    if tags:
        details["edition"]=" · ".join(dict.fromkeys(tags))[:100]
    if not tags and headline.endswith("+"):
        details["edition"]=headline[:70]
    if pg.published:
        details["published"]=pg.published
    if len(pg.blocks)<=1 and size_label(str(j.get("fileSize",""))):
        details["size"]=size_label(str(j["fileSize"]))
    return dict(
        headline=headline,details=details,sections=pg.blocks,
        downloadPage="https://www.rockmods.net"+active[0] if active and len(set(active))==1 else "",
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


# Publisher text is descriptive only. Never populate size, signing or variant keys from it.
SIZE = re.compile(r"(?i)\b(\d{1,5}(?:[.,]\d{1,3})?)\s*([KMG]i?B)\b")
MOD = re.compile(r"(?i)\bmod\s*#?\s*(\d{1,3})\b")


def clean(text):
    import unicodedata
    return " ".join("".join(c if c.isprintable() and unicodedata.category(c)!="Cf" else " "
                            for c in text).split())


def size_label(text):
    m=SIZE.search(text)
    return (m[1]+" "+m[2].upper().replace("IB","iB")) if m else ""


def description(item, chosen="", options=()):
    def panel_text(text):
        return re.sub(r"(?i)(?:\s*Link\s*[1-9])+$","",clean(text)).strip()[:160]
    chosen=panel_text(chosen)
    options=list(dict.fromkeys(panel_text(x) for x in options))
    info=dict(item.get("details",{}))
    info["version"]=item["version"]
    if options and len(options)>1:
        info["options"]=list(options)[:6]
    if chosen:
        size=size_label(chosen)
        if size:
            info["size"]=size
        name=re.sub(r"(?i)^(?:Free )?Download\b","",SIZE.sub("",chosen)).strip()
        abi=re.search(r"(?i)\b(?:universal|noarch|all abis|(?:armeabi-v7a|arm64(?:-v8a)?|armv?7|arm|v7|x86(?:_64)?|aarch64)"
                      r"(?:\s*[+|,/]\s*(?:arm[\w-]*|x86(?:_64)?|aarch64))*)\b",name)
        if abi:
            info["abi"]=abi[0]
            name=name[:abi.start()]+name[abi.end():]
        name=MOD.sub(r"Mod \1",name.strip().strip("()").strip())
        if name:
            info["variant"]=name[:70]
    sections=item.get("sections",{})
    index=MOD.search(chosen)
    claims=sections.get(index[1],[]) if index else next(iter(sections.values())) if len(sections)==1 else []
    credits=[]
    short=[]
    for text in claims:
        m=re.search(r"(?i)\b(?:credit\s*:|(?:mod(?:ded)?|release[d]?|patched|made) by)\s+(.{2,70})$",text)
        if m:
            credits.append(re.split(r"(?i),\s*released? by ",m[1])[0].strip(" .★"))
        elif re.match(r"(?i)^size\s*:",text):
            if size_label(text) and "size" not in info and len(options)<=1:
                info["size"]=size_label(text)
        elif len(short)<3 and 4<=len(text)<=110 and not re.search(
                r"(?i)^(?:CPU|languages?|screen DPI|architectur|note|https?|www\.)|https?://|t\.me/|@", text):
            short.append(text)
    if credits:
        info["credit"]=" · ".join(dict.fromkeys(credits))[:100]
    if short and not info.get("edition") and re.search(r"(?i)pro / paid features unlocked",short[0]):
        info["edition"]="Pro / Paid"
    if short:
        info["claims"]=short
    return info


class Controls(HTMLParser):
    """Read only variant panels with local file controls. Ignore unrelated body text and scripts."""
    def __init__(self):
        super().__init__()
        self.stack=[]
        self.rows=[]
        self.controls={}
        self.heading=""
        self.version=""

    def handle_starttag(self,tag,attrs):
        if tag in ("h1","p","a","span","div"):
            self.stack.append((tag,dict(attrs).get("href") or "",[]))

    def handle_data(self,data):
        if self.stack and self.stack[-1][0] in ("p","h1","span","a"):
            self.stack[-1][2].append(data)

    def handle_endtag(self,tag):
        if not self.stack or self.stack[-1][0]!=tag:
            return
        _,link,parts=self.stack.pop()
        text=clean("".join(parts))
        if tag=="h1":
            self.heading=text
        if tag=="p" and self.heading and not self.version and text.startswith("v"):
            self.version=text[1:].split(" - ",1)[0].strip()
        if tag=="span" and re.match(r"(?i)^(?:free )?download\b",text):
            self.rows.append([[text],False,False])
        elif self.rows and tag=="span" and not self.rows[-1][1] and 0<len(text)<60:
            self.rows[-1][0].append(text)
        if tag=="a" and self.rows:
            row=self.rows[-1]
            if re.fullmatch(r"Link\s*\d+",text,re.I):
                row[2]=True
            elif text:
                return
            if re.fullmatch(r"/file/[A-Za-z0-9_-]{3,240}",link):
                row[1]=True
                self.controls.setdefault(len(self.rows)-1,[]).append(link)


def score(item,text,family=None):
    from free_links import restricted
    from targets import rank
    if restricted(text):
        return None
    if item.get("customVariant"):
        if not re.search(item["variant"],text,re.I):
            return None
    elif family is not None and not (
            family.strip().lower()=="download" or re.search(r"(?i)normal version|universal",text)
            or re.fullmatch(r"Download \(Android [0-9.L]+\+\)",family,re.I)):
        return None
    if item.get("abiPattern") and not re.search(item["abiPattern"],text,re.I):
        return None
    value=rank(text,item.get("abis",[]),item.get("sdk",0))
    if value==(0,0) and not item.get("abiPattern"):
        return None
    return value


def download_info(item,blob,controls=None):
    page=Controls()
    page.feed(blob.decode("utf-8"))
    if page.version!=item["version"] or page.heading!=item["headline"]:
        return description(item)
    options={}
    paths={}
    for idx,(fields,linked,grouped) in enumerate(page.rows):
        if not linked:
            continue
        text=" ".join(fields[:4])
        value=score(item,text,fields[0] if grouped else None)
        if value is not None:
            options[text]=value
            paths.setdefault(text,[]).extend(page.controls.get(idx,[]))
    top=max(options.values(),default=None)
    best=[text for text in options if options[text]==top]
    if len(best)!=1:
        info=description(item)
        info.pop("size",None)
        info["options"]=list(options)[:6]
        return info
    if controls is not None:
        controls.extend(paths[best[0]][:5])
    return description(item,best[0],options)


def public_card(link):
    """Only public file pages, never an expiring /file/ URL or a transfer URL."""
    from free_links import approved_mirror
    return bool(approved_mirror(link) and re.fullmatch(
        r"https://devuploads\.com/[a-zA-Z0-9_-]{5,32}(?:\.html)?",link))


class FileCard(HTMLParser):
    """Metadata shown above the mirror's human check. Ignore promotions and scripts."""
    def __init__(self):
        super().__init__()
        self.field=None
        self.parts=[]
        self.sizes=set()

    def handle_starttag(self,tag,attrs):
        classes=(dict(attrs).get("class") or "").split()
        if tag in ("p","span","div") and {"file-card-meta","dl-url"}.intersection(classes):
            self.field=tag
            self.parts=[]

    def handle_data(self,text):
        if self.field:
            self.parts.append(text)

    def handle_endtag(self,tag):
        if self.field==tag:
            text=clean(" ".join(self.parts))
            self.sizes.update(size_label(m[0]) for m in SIZE.finditer(text))
            self.field=None


def mirror_details(link,body):
    if not public_card(link):
        return {}
    card=FileCard()
    card.feed(body)
    info={"mirror":link}
    if len(card.sizes)==1:
        info.update(size=next(iter(card.sizes)),sizeSource="DevUploads")
    return info
