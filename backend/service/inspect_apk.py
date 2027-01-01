"""Independent evidence axes. APK claims and strings never attest authorship."""

from common import *
import metadata, fingerprint


def inspect(sha):
    f = locate(sha)
    sdk = int(CONFIG.get("sdk", 35))
    path = CACHE / (sha + f".sdk{sdk}.json")
    stamp = [f.stat().st_size, f.stat().st_mtime_ns, f.stat().st_ctime_ns]
    prior = read(path)
    if prior.get("stamp") == stamp and prior.get("schema") == 4:
        return prior
    checkfile(f, sha, stamp[0])
    m = metadata.read(f, sdk)
    fp = fingerprint.fingerprint(f)
    need(fp["sha"] == sha, "changed while reading")
    result = dict(schema=4, stamp=stamp, meta=m, fp=fp)
    save(path, result)
    return result


def delta(left, right):
    a, b = left["meta"], right["meta"]
    d = fingerprint.compare(left["fp"], right["fp"])
    text = [d["summary"] + (" · " + ", ".join(d["changed"]) if d["changed"] else "")]
    if a["cert"] != b["cert"]:
        text.append("signer changed")
    if a["manifest"] == b["manifest"]:
        text.append("decoded manifest unchanged")
    for tag in sorted(a["names"].keys() | b["names"].keys()):
        x, y = set(a["names"].get(tag, [])), set(b["names"].get(tag, []))
        if x != y:
            text.append(
                f"{tag} +{len(y-x)} −{len(x-y)}"
                + (" " + ", ".join(sorted(y - x)[:5]) if "permission" in tag else "")
            )
    if "dex" in d["changed"]:
        text.append(
            "class index "
            + ("changed" if d["classIndexChanged"] else "unchanged")
            + " (%s → %s)" % tuple(d["classes"])
        )
    if (
        not d["classIndexChanged"]
        and left["fp"].get("locations")
        and left["fp"]["locations"] != right["fp"].get("locations")
    ):
        text.append("class locations changed across DEX containers")
    if d["packaging"]:
        text.append("ZIP layout changed")
    missing = set(left["fp"]["markers"]) - set(right["fp"]["markers"])
    if missing:
        text.append(
            "absent markers · " + ", ".join(sorted(missing)) + " · check feature continuity"
        )
    return " · ".join(text)


def comparison(pkg, sha, profile, row, prev):
    current = inspect(sha)
    m = current["meta"]
    fp = current["fp"]
    need(pkg == m["pkg"], "package mismatch")
    notes = [
        "Outer APK · "
        + " + ".join(m["schemes"])
        + " · SDK ≥"
        + str(m["minimum"])
        + " · "
        + (", ".join(m["abi"]) or "no ABI libraries")
    ]
    if m["names"].get("uses-permission"):
        notes.append(
            str(len(m["names"]["uses-permission"]))
            + " declared permissions · "
            + str(
                sum(
                    len(m["names"].get(k, []))
                    for k in ("activity", "activity-alias", "provider", "receiver", "service")
                )
            )
            + " components"
        )
    if fp["markers"]:
        notes.append("String evidence only · " + ", ".join(fp["markers"] + fp["versions"][:3]))
    receipt = CONFIG.get("receipts", {}).get(sha, {})
    if receipt.get("package") == pkg and receipt.get("patches"):
        notes.append("Owner build record · " + str(receipt["patches"])[:350])
    else:
        notes.append("Patch selection and feature parity unconfirmed")
    if row["code"] == m["code"]:
        notes.append("Same version code · compare installed bytes on phone")
    if m["code"] < row["code"]:
        notes.append("Older Android code")
    for label, old in [
        ("Saved baseline", profile.get("baseline")),
        ("Previous offer", prev),
        ("Upstream", profile.get("upstream")),
    ]:
        if not old or old == sha:
            continue
        try:
            prior = inspect(old)
            a = prior["meta"]
            if (
                a["pkg"] != pkg
                or label == "Upstream"
                and (a["code"] != m["code"] or a["version"] != m["version"] or a["abi"] != m["abi"])
            ):
                continue
            notes.append(label + " " + old[:12] + " · " + delta(prior, current))
        except Exception:
            prior = read(CACHE / (old + ".baseline")) if re.fullmatch("[a-f0-9]{64}", old) else {}
            if prior.get("sha") == old:
                d = fingerprint.compare(prior, fp)
                notes.append(
                    label
                    + " "
                    + old[:12]
                    + " · "
                    + d["summary"]
                    + " · "
                    + ", ".join(d["changed"])
                    + " · class index "
                    + ("changed" if d["classIndexChanged"] else "unchanged")
                )
            else:
                notes.append(label + " unavailable for comparison")
    return m, notes
