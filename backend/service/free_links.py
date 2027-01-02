"""Free acquisition routes. An edition name is not a download entitlement."""

import re
import unicodedata
from urllib.parse import unquote, urlsplit

# Use this on control text, destinations and link context, never on an app's title.
_RESTRICTED = re.compile(
    r"(?<![a-z0-9])(?:v[\W_]*i[\W_]*p|premium|paid|members?[\W_]*only|"
    r"(?:google[\W_]*)?play(?:[\W_]*store)?|market:|subscription|subscribe)"
    r"(?=$|[^a-z0-9]|download|link|access|only)|play[.]google[.]com|market[.]android[.]com",
    re.I,
)


def restricted(text):
    value = str(text or "")
    for _ in range(4):
        value = unicodedata.normalize("NFKC", value)
        value = "".join(c for c in value if unicodedata.category(c) != "Cf")
        # Product labels/filenames may mention paid editions. Never strip a
        # service tier, path segment, host, query flag or purchase control.
        check = re.sub(r"(?i)\b(premium|vip)(?=[ _.-]+(?:edition|mod(?:ded)?|unlocked|apk\b|arm(?:64|7)|v?\d+\.\d+))", "", value)
        # A generated mirror may embed an APK filename in the path or a
        # filename query parameter. Match only the leaf of a versioned APK.
        # A paid host, tier, route, button or sibling query flag still vetoes it.
        check=re.sub(r"(?i)([?&]response-content-disposition=)([^&#\s]+)",
                     lambda m:m.group(1)+unquote(m.group(2)),check)
        def filename(m):
            name=m.group(2)
            if not re.search(r"\d+\.\d+",name) or re.search(
                r"(?i)(?:premium|vip)[\W_]*(?:only|access|links?|server|downloads?|service|account|mirror|users?|members?|subscription)",name
            ):
                return m.group()
            return m.group(1)+re.sub(r"(?i)(?<![a-z0-9])(?:premium|vip)(?![a-z0-9])","edition",name)
        check=re.sub(r"""(?ix)
            (/|[?&](?:
                (?:file|filename|name)=|
                response-content-disposition=attachment[ +]*;[ +]*filename=[\"']?
            ))
            ([^/?&#\\;\"']{1,255}\.apk)(?=[\"'?#&\s]|$)
        """,filename,check)
        if _RESTRICTED.search(check) or re.search(
            r"(?i)\b(?:pro|plus)[\W_]+(?:only|members|subscription|server|access)\b", value
        ):
            return True
        decoded = unquote(value)
        if decoded == value:
            return False
        value = decoded
    return True


def approved_mirror(link):
    return bool(
        isinstance(link, str)
        and not restricted(link)
        and re.fullmatch(
            r"https://(?:(?:uploadrar\.com|upfilesgo\.com|frdl\.my|mega4upload\.net|devuploads\.com|zdrive\.to)/[a-zA-Z0-9_-]{5,32}(?:\.html)?|"
            r"(?:www\.)?mediafire\.com/file/[a-zA-Z0-9_-]{5,32}/[A-Za-z0-9._%+-]{1,180}\.apk/file|gofile\.io/d/[A-Za-z0-9_-]{5,24})", link
        )
    )


def message_links(msg, entity_type):
    """Return all metadata references and separately the eligible mirror URLs."""
    body = msg.message or ""
    raw = body.encode("utf-16-le")
    refs, denied = {}, set()

    def add(link, label):
        if link:
            refs[link]=None
            if restricted(label):
                denied.add(link)

    for entity in msg.entities or []:
        if isinstance(entity, entity_type):
            a = entity.offset * 2
            b = a + entity.length * 2
            # Telegram uses UTF-16 offsets. Include any heading on this line.
            prefix = raw[:a].decode("utf-16-le", "replace").split("\n")
            label = raw[a:b].decode("utf-16-le", "replace")
            context = prefix[-1].strip() or (prefix[-2].strip() if len(prefix)>1 else "")
            add(entity.url, link_context(context, label))
    for row in msg.buttons or []:
        for button in row:
            add(button.url, button.text)
    previous = ""
    for line in body.splitlines():
        for hit in re.finditer(r"https://[^\s<>]+", line):
            label = line[: hit.start()].strip()
            add(hit.group().rstrip(".,;)"), link_context(label or previous, ""))
        previous = line.strip() if len(line.strip()) <= 80 else ""
    # Duplicate occurrences with conflicting labels are never a safe free choice.
    return set(refs), [link for link in refs if link not in denied and approved_mirror(link)]


def link_context(context, label):
    section = re.split(r"[|•]", context)[-1].strip()
    # A versioned headline is about the application. Service labels on the
    # same line remain binding, including ones above an embedded hyperlink.
    if re.search(r"\d+[.]\d+", section) and not re.search(
        r"(?i)(?:vip|paid|premium)[\W_]*(?:only|links?|download|access|server|mirror|members)|subscribe|play store|members? only", section
    ):
        section = ""
    return section + " " + label


def release_fields(text):
    def first(pattern):
        hit = re.search(pattern,text,re.I)
        return hit.group(1) if hit else ""
    hashes = {s.lower() for s in re.findall(r"(?i)\bsha[\s-]*256\b[\s:=`*]*([a-f0-9]{64})\b",text)}
    sizes={(m[1],m[2][0].upper()+("i" if len(m[2])==3 else "")+"B")
           for m in re.finditer(r"(?i)\b(\d{1,6}(?:[.,]\d{1,3})?)\s*([MGK]i?B)\b",text)}
    size,unit=next(iter(sizes)) if len(sizes)==1 else ("","")
    return dict(advertisedVersion=first(r"(?<![.\d])v?(\d+(?:\.\d+){2,4})\b"),
                build=first(r"\b(?:build|b|version code)\s*[:#-]?\s*(\d+)\b") or first(r"\d+\.\d+\.\d+\s*\((\d+)\)"),
                architectures=list(dict.fromkeys(x.lower() for x in re.findall(r"(?i)\b(?:arm64(?:-v8a)?|arm7|armeabi-v7a|universal|x86_64)\b",text))),
                advertisedMB=size if unit in ("MB","MiB") else "",
                sizeLabel=(size+" "+unit).strip(),
                advertisedSha=next(iter(hashes)) if len(hashes)==1 else "",
                ambiguousHash=len(hashes)>1)


def permitted_url(link, hosts):
    if not isinstance(link, str) or restricted(link) or len(link) > 4096:
        return False
    if "\\" in link or any(ord(c) < 33 for c in link):
        return False
    try:
        u = urlsplit(link)
        host = u.hostname or ""
        return (
            u.scheme == "https"
            and "@" not in u.netloc
            and (
                u.port in (None, 443)
                or (u.port == 183 and host.endswith(".uploadrar.com"))
            )
            and any(host == domain or host.endswith("." + domain) for domain in hosts)
        )
    except ValueError:
        return False
