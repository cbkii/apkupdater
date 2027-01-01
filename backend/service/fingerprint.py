"""Bounded, non-executing comparison. Return digests and counts, no file contents."""

import hashlib, re, struct, zipfile, json
from pathlib import Path


def digest(data):
    return hashlib.sha256(data).hexdigest()


def aggregate(values):
    return digest(json.dumps(sorted(values), separators=(",", ":")).encode())


def fingerprint(f):
    with f.open("rb") as src:
        sha = hashlib.file_digest(src, "sha256").hexdigest()
    with zipfile.ZipFile(f) as z:
        assert sum(i.file_size for i in z.infolist()) < 1500000000 and len(z.infolist()) < 100000
        groups = {}
        classes = []
        layout = []
        markers = set()
        versions = set()
        for i in z.infolist():
            n = i.filename
            if i.is_dir():
                continue
            kind = (
                "signatures"
                if re.fullmatch("META-INF/(MANIFEST.MF|[^/]+[.](SF|RSA|DSA|EC))", n, re.I)
                else (
                    "dex"
                    if re.fullmatch("classes[0-9]*[.]dex", n)
                    else (
                        "manifest"
                        if n == "AndroidManifest.xml"
                        else (
                            "native"
                            if n.endswith(".so")
                            else (
                                "embedded"
                                if n.endswith((".apk", ".apks"))
                                else (
                                    "resources"
                                    if n.startswith("res/") or n == "resources.arsc"
                                    else "assets" if n.startswith("assets/") else "other"
                                )
                            )
                        )
                    )
                )
            )
            assert i.file_size < 450000000
            with z.open(i) as stream:
                h = hashlib.file_digest(stream, "sha256").hexdigest()
            groups.setdefault(kind, []).append((n, h))
            if kind in ("dex", "manifest"):
                data = z.read(i)
                lower = data.lower()
                for key in (
                    b"revanced",
                    b"morphe",
                    b"integrations",
                    b"lspatch",
                    b"patches.json",
                    b"patcher",
                    b"patches/version",
                    b"ext/patches/",
                ):
                    if key in lower:
                        markers.add(key.decode())
                for m in re.finditer(
                    rb"(?i)(?:revanced|patcher|integrations)[ -]?v?([0-9]+[.][0-9]+[.][0-9]+)", data
                ):
                    versions.add(m[0].decode())
                if kind == "dex" and data[:4] == b"dex\n":
                    u = lambda off: struct.unpack_from("<I", data, off)[0]
                    nc = u(96)
                    if nc >= 300000 or len(classes) + nc > 700000:
                        raise ValueError("class limit")
                    for j in range(nc):
                        entry = u(u(100) + 32 * j)
                        pos = u(u(60) + 4 * u(u(68) + 4 * entry))
                        for _ in range(5):
                            if not data[pos] & 128:
                                break
                            pos += 1
                        else:
                            raise ValueError("invalid class descriptor")
                        end = data.index(0, pos + 1, pos + 2048)
                        name = data[pos + 1 : end].hex()
                        layout.append((n, name))
                        classes.append(name)
        return dict(
            sha=sha,
            groups={k: [len(rows), aggregate(rows)] for k, rows in groups.items()},
            locations=aggregate(layout),
            classes=[len(classes), aggregate(classes)],
            markers=sorted(markers),
            versions=sorted(versions)[:10],
            packaging=aggregate(
                [(i.filename, i.compress_type, i.compress_size, i.date_time) for i in z.infolist()]
            ),
        )


def compare(a, b):
    changes = [
        k
        for k in sorted(set(a["groups"]) | set(b["groups"]))
        if a["groups"].get(k) != b["groups"].get(k)
    ]
    title = (
        "Identical file"
        if a["sha"] == b["sha"]
        else (
            "No payload difference found"
            if not set(changes) - {"signatures"}
            else (
                "Code containers changed"
                if set(changes) & {"dex", "native"}
                else "Non-code content changed"
            )
        )
    )
    return dict(
        summary=title,
        changed=changes,
        classes=[a["classes"][0], b["classes"][0]],
        classIndexChanged=a["classes"] != b["classes"],
        packaging=a["packaging"] != b["packaging"],
        markers=b["markers"],
        versions=b["versions"],
    )
