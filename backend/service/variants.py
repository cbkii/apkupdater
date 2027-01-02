"""Conservative release classification. Keep in sync with Android Variant.kt."""
import hashlib
import re

FIELDS = {"installedName", "installedVariant", "installedSha", "variantOnly", "variantPrefer", "variantExclude"}
NUMBER = re.compile(r"(?<![a-z0-9])v?(\d+(?:\.\d+)*)(?!\d)", re.I)
SERIES = re.compile(r"(?:^|[^a-z])(alpha|beta|nightly|preview|canary|rc|dev)(?![a-z])", re.I)
BUILD = re.compile(r"(?<![a-z0-9])(?:v?\d+(?:\.\d+)+|build[-_ ]?\d+)(?![a-z0-9])", re.I)


def validate(row):
    def key(value):
        return isinstance(value, str) and re.fullmatch("[a-f0-9]{64}|", value)
    if FIELDS.intersection(row):
        if (not FIELDS.issubset(row) or not isinstance(row["installedName"], str)
                or len(row["installedName"]) > 160 or not isinstance(row["variantExclude"], list)
                or len(row["variantExclude"]) > 80
                or not all(key(row[k]) for k in FIELDS - {"installedName","variantExclude"})
                or not all(v and key(v) for v in row["variantExclude"])):
            raise ValueError("invalid variant rules")


def track(text):
    m = SERIES.search(text)
    return m[1].lower() if m else "stable"


def progression(old, new):
    a, b = (NUMBER.search(s[:160]) for s in (old,new))
    if not a or not b or track(old) != track(new):
        return None
    x,y = (list(map(int, m[1].split("."))) for m in (a,b))
    if (len(x) == 1) != (len(y) == 1):
        return None
    n = max(len(x),len(y))
    x.extend([0]*(n-len(x)))
    y.extend([0]*(n-len(y)))
    if x==y and track(old)!="stable":
        seq=r"(?:alpha|beta|nightly|preview|canary|rc|dev)[ ._-]*(\d+)"
        a,b=(re.search(seq,s[:160],re.I) for s in (old,new))
        if a and b:return (int(b[1])>int(a[1]))-(int(b[1])<int(a[1]))
    return (y > x) - (y < x)


def identity(o):
    def norm(value):
        return re.sub("[^a-z0-9]+", " ", BUILD.sub(" ", value.lower())).strip()
    channel = o.get("channel") or {}
    author = channel.get("originalPost","").rpartition("/")[0] or channel.get("original","")
    edition = o.get("edition","")
    if edition == "Broadcast":
        edition = channel.get("advertised","")
    family = ",".join(sorted(s for s in (o.get("facts") or {}).get("markers",[])
                             if s in ("revanced","morphe","lspatch")))
    text = "|".join([o["pkg"],norm(author),norm(edition),family,track(o.get("version",""))])
    return hashlib.sha256(text.encode()).hexdigest()


def allowed(row, key):
    return ((not row.get("variantOnly") or row["variantOnly"] == key)
            and (not row.get("variantExclude") or bool(key) and key not in row["variantExclude"]))


def classify(row, o, public_key, *, preferences=True):
    if row.get("installedSha") and row["installedSha"] == o.get("sha"):
        return "Installed"
    code = o.get("code",0)
    if not code or not row.get("code"):
        published=o.get("version") or (o.get("listing") or {}).get("version") or (o.get("channel") or {}).get("advertisedVersion","")
        if progression(row.get("installedName",""),published)==-1:
            return "Downgrade"
        return "Unverified"
    version = o.get("version","")
    delta = progression(row.get("installedName",""),version)
    if code < row["code"] or delta == -1:
        return "Downgrade"
    if code == row["code"] or delta == 0:
        return "Rebuild"
    if (delta != 1 or not row.get("signer") or row["signer"] != o.get("cert")
            or row["signer"] == public_key or o.get("verification") != "signature verified"
            or not o.get("sha") or o.get("issue") and not o["issue"].startswith("Stale")):
        return "Alternative"
    channel = o.get("channel") or {}
    if progression(row.get("installedName",""),(o.get("listing") or {}).get("version",""))==-1:
        return "Alternative"
    upstream = channel.get("advertisedVersion")
    if upstream and progression(upstream,version) != 0:
        return "Alternative"
    build = str(channel.get("build",""))
    if build.isdigit() and build != str(code):
        return "Alternative"
    if o.get("edition")=="Broadcast" and not (channel.get("advertised") or channel.get("original")):
        return "Unverified"
    key = identity(o)
    installed = row.get("installedVariant")
    linked = row.get("installedSha") and o.get("predecessor") == row["installedSha"] and o.get("variant") == key
    if (installed and installed != key) or (not installed and o["source"]!="Project" and not linked):
        return "Alternative"
    if preferences and (not allowed(row,key) or row.get("variantPrefer") and row["variantPrefer"]!=key):
        return "Alternative"
    return "Upgrade"
