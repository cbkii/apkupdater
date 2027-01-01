import re, zipfile, subprocess as sp, hashlib


def read(f, sdk=36):
    def run(cmd):
        res = sp.run(list(map(str, cmd)), capture_output=True, stdin=sp.DEVNULL, timeout=78)
        if res.returncode:
            raise ValueError("invalid APK or signature")
        return res.stdout.decode("utf-8", "replace")

    with zipfile.ZipFile(f) as z:
        if len(z.infolist()) >= 85000 or sum(i.file_size for i in z.infolist()) >= 1500000000:
            raise ValueError("archive limits")
        if len(set(z.namelist())) != len(z.namelist()) or "AndroidManifest.xml" not in z.namelist():
            raise ValueError("invalid or incomplete archive")
        if any(
            i.flag_bits & 1
            or i.filename.startswith("/")
            or ".." in i.filename.split("/")
            or chr(92) in i.filename
            or i.file_size > 450000000
            for i in z.infolist()
        ):
            raise ValueError("unsafe archive")
        embedded = sum(x.lower().endswith((".apk", ".apks", ".xapk")) for x in z.namelist())
        abi = sorted(
            set(n.split("/")[1] for n in z.namelist() if re.fullmatch("lib/[^/]+/[^/]+[.]so", n))
        )
    certs = run(
        [
            "apksigner",
            "-JXmx320m",
            "verify",
            "--min-sdk-version",
            str(sdk),
            "--max-sdk-version",
            str(sdk),
            "--verbose",
            "--print-certs",
            f,
        ]
    )
    (cert,) = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certs)
    schemes = re.findall(r"Verified using (v[.\d]+).*?: true", certs)
    body = run(["aapt", "dump", "badging", f])
    attrs = dict(re.findall(r"(\w+)='([^']*)'", body.splitlines()[0]))
    if "split" in attrs:
        raise ValueError("split needs complete set")
    xml = run(["aapt", "dump", "xmltree", f, "AndroidManifest.xml"])
    names = {}
    tag = ""
    for line in xml.splitlines():
        if line.strip().startswith("E: "):
            tag = line.strip()[3:].split()[0]
        elif (
            tag
            in (
                "activity",
                "activity-alias",
                "receiver",
                "service",
                "provider",
                "uses-permission",
                "uses-permission-sdk-23",
            )
            and "A: android:name" in line
        ):
            val = re.search(r'="([^"]+)"', line)
            if val:
                names.setdefault(tag, []).append(val[1])
    minimum = int(next(iter(re.findall(r"sdkVersion:'([0-9]+)'", body)), 1))

    return dict(
        minimum=minimum,
        names=names,
        manifest=hashlib.sha256(re.sub(r"\(line=\d+\)", "", xml).encode()).hexdigest(),
        pkg=attrs["name"],
        version=attrs["versionName"],
        code=int(attrs["versionCode"]),
        cert=cert,
        schemes=schemes,
        embedded=embedded,
        abi=abi,
        size=f.stat().st_size,
    )
