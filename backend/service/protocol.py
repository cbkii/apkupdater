import base64, contextlib, datetime, hashlib, io, json, re, shutil, time, zipfile, tempfile
from pathlib import Path
from common import *
import assets, metadata

providers = ["Telegram", "RockMods", "Other Telegram", "Mod asset", "Project", "Direct asset"]
packages = sorted(CONFIG["apps"])
POLICY = R / "feedback.json"
INDEX = R / "index.json"
TEST = "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc"


def digest(obj):
    return hashlib.sha256(
        json.dumps(obj, sort_keys=True, separators=(",", ":")).encode()
    ).hexdigest()


def accept(req):
    need(req.get("schema") == 2 and set(req) == {"schema", "base", "items"}, "version")
    st = read(POLICY)
    rules = req["items"]
    need(isinstance(rules, dict) and len(rules) <= len(packages) + 80, "packages")
    for pkg, row in rules.items():
        need(
            re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+", pkg)
            and len(pkg) <= 220,
            "package",
        )
        links = row.get("links", [])
        need(type(links) == list and len(links) <= 40, "links")
        for link in links:
            assets.check(link)
        need(pkg in packages or set(row["sources"]) <= {"Direct asset"}, "profile")
        need(re.fullmatch("[a-f0-9]{64}|", row.get("signer", "")), "signer")
        need(
            set(row) - {"links", "signer"}
            == {"sources", "only", "ignore", "prefer", "skip", "code", "history"},
            "fields",
        )
        need(
            isinstance(row["sources"], list)
            and set(row["sources"]) <= set(providers)
            and len(row["sources"]) <= len(providers),
            "sources",
        )
        need(
            all(type(row[k]) == str and len(row[k]) <= 512 for k in ("only", "prefer"))
            and type(row["code"]) == int
            and row["code"] >= 0,
            "settings",
        )
        for key in ("ignore", "skip", "history"):
            need(
                type(row[key]) == list
                and len(row[key]) <= 80
                and all(type(x) == str and len(x) <= 512 for x in row[key]),
                "values",
            )
    token = digest(rules)
    if st.get("token", "") not in (req["base"], token):
        return dict(schema=2, conflict=True, token=st["token"])
    if st.get("token") != token:
        save(POLICY, dict(token=token, items=rules, at=int(time.time())))
    return dict(schema=2, token=token, conflict=False)


def permitted(row, src, label, sha="", link=""):
    key = src + "|" + label + "|" + (link if src == "Direct asset" else "")
    return (
        src in row["sources"]
        and (not row["only"] or key == row["only"])
        and key not in row["ignore"]
        and (not sha or sha not in row["skip"])
    )


def put(
    row,
    src,
    label,
    link,
    version,
    stage,
    *,
    when=None,
    stamp="",
    evidence="",
    sha="",
    code=0,
    cert="",
    size=0,
    issue="",
    verification="unverified"
):
    date = stamp or datetime.datetime.fromtimestamp(
        when or time.time(), datetime.timezone.utc
    ).strftime("%Y-%m-%d %H:%M UTC")
    return dict(
        source=src,
        edition=label,
        link=link,
        version=version,
        date=date,
        issue=issue,
        sha=sha,
        code=code,
        cert=cert,
        size=size,
        stage=stage,
        evidence=evidence,
        verification=verification,
        preferred=row["prefer"]
        == src + "|" + label + "|" + (link if src == "Direct asset" else ""),
    )


def inspect_nested(f, sha):
    path = CACHE / (sha + ".nested")
    memo = read(path)
    if memo:
        return memo["notes"]
    notes = []
    with zipfile.ZipFile(f) as archive:
        nested = [
            e for e in archive.infolist() if e.filename.lower().endswith((".apk", ".apks", ".xapk"))
        ]
        for i, e in enumerate(nested[:2], 1):
            tag = "Embedded file " + str(i) + " • "
            if not 1 <= e.file_size <= 32 * 1024**2:
                notes.append(tag + "size outside inspection budget")
                continue
            try:
                with tempfile.TemporaryDirectory(dir=CACHE) as t:
                    inner = Path(t) / "component.apk"
                    inner.write_bytes(archive.read(e))
                    with zipfile.ZipFile(inner) as apk:
                        if "AndroidManifest.xml" not in apk.namelist():
                            notes.append(
                                tag
                                + "ZIP without AndroidManifest.xml • "
                                + str(sum(n.endswith(".dex") for n in apk.namelist()))
                                + " DEX entries. No standalone APK identity."
                            )
                            continue
                    m = metadata.read(inner)
                    notes.append(
                        tag
                        + m["pkg"]
                        + " • "
                        + ",".join(m["schemes"])
                        + " signer "
                        + m["cert"][:16]
                    )
            except Exception:
                notes.append(
                    tag + "signature or structure unverified. Outer verdict is independent."
                )
        if len(nested) > 2:
            notes.append(str(len(nested) - 2) + " additional embedded files not inspected")
    save(path, dict(notes=notes))
    return notes


def handle(command, out):
    need((R / "enabled").is_file(), "disabled")
    # A profile ping takes an atomic snapshot even while an acquisition holds the writer lease.
    with (
        contextlib.nullcontext() if command == "profiles2" else lease()
    ), contextlib.redirect_stdout(io.StringIO()):
        if command == "profiles2":
            res = dict(schema=2, packages=packages, token=read(POLICY).get("token", ""))
        elif re.fullmatch("sync2 [A-Za-z0-9_-]{10,48000}", command):
            raw = command[6:]
            res = accept(json.loads(base64.urlsafe_b64decode(raw + "=" * (-len(raw) % 4))))
        elif re.fullmatch(r"catalog2 [a-f0-9]{64}(?: [A-Za-z0-9._]{3,220})?", command):
            res = catalog(*command.split()[1:])
        elif re.fullmatch("fetch2 [a-f0-9]{64} [a-f0-9]{64}", command):
            _, token, sha = command.split()
            st = read(POLICY)
            idx = read(INDEX)
            need(st["token"] == token == idx["token"], "stale")
            obj = idx["files"][sha]
            need(
                0 <= time.time() - obj["at"] < 14400
                and permitted(
                    st["items"][obj["pkg"]], obj["source"], obj["label"], sha, obj["link"]
                ),
                "unavailable",
            )
            f = locate(sha)
            checkfile(f, sha, obj["size"])
            with f.open("rb") as stream:
                shutil.copyfileobj(stream, out, 1024 * 1024)
            return
        else:
            raise ValueError("Unsupported")
        data = json.dumps(res, ensure_ascii=True, separators=(",", ":")).encode()
        need(len(data) < 1048576, "response too large")
        out.write(data)


import acquisition, channels, inspect_apk, projects


def proof(pkg, row, src, label, link, sha, stamp, profile, ledger):
    need(permitted(row, src, label, sha, link), "not permitted")
    key = digest([pkg, src, label, link if src == "Direct asset" else ""])
    history = ledger.get(key, [])
    prev = next((x["sha"] for x in history if x["sha"] != sha), None)
    metadata = inspect_apk.inspect(sha)["meta"]
    if metadata["pkg"] != pkg:
        return put(
            row,
            src,
            label,
            link,
            metadata["version"],
            "mismatch",
            issue="Different package · " + metadata["pkg"],
        )
    m, notes = inspect_apk.comparison(pkg, sha, profile, row, prev)
    verdict = "signature verified"
    if m["embedded"]:
        notes.extend(inspect_nested(locate(sha), sha))
    if m["cert"] == TEST:
        notes.append("Public Android test key · verify publisher independently")
    if row.get("signer") and row["signer"] != m["cert"]:
        verdict = "signer review"
        notes.append("Signer changed · check forward rotation on device")
    if m["abi"] and not set(m["abi"]).intersection(CONFIG.get("abi", m["abi"])):
        verdict = "architecture review"
    if m["minimum"] > CONFIG.get("sdk", 35):
        verdict = "SDK review"
    if sha in [v.split()[-1] for v in row["history"] if v.split()]:
        notes.append("Previously confirmed on this device")
    if not history or history[0]["sha"] != sha:
        history = [
            dict(sha=sha, code=m["code"], version=m["version"], at=int(time.time()), cert=m["cert"])
        ] + history[:5]
        ledger[key] = history
    for x in history[1:4]:
        notes.append("Earlier · " + x["version"] + " · " + x["sha"][:12])
    return put(
        row,
        src,
        label,
        link,
        m["version"],
        "cached",
        sha=sha,
        cert=m["cert"],
        code=m["code"],
        size=m["size"],
        stamp=stamp,
        verification=verdict,
        evidence="\n".join(notes)[:3000],
    )


def catalog(token, only=""):
    st = read(POLICY)
    need(token == st.get("token") and (not only or only in st["items"]), "stale")
    rules = st["items"]
    tasks = []
    start = time.monotonic()
    errors = set()
    session = {}
    jobs = read(R / "jobs.json")
    ledger = read(R / "history.json")
    idx = read(INDEX)
    old = read(R / "results.json")
    answers = {}

    def remaining():
        return (65 if only else 80) - (time.monotonic() - start)

    for pkg, row in rules.items():
        if only and only != pkg:
            continue
        p = CONFIG["apps"].get(pkg, {})
        for n, src in enumerate(row["sources"]):

            def queue(label, kind, arg, link=""):
                if not permitted(row, src, label, link=link):
                    return
                key = digest([pkg, src, label, kind, arg])
                score = (
                    -1
                    if row["prefer"]
                    == src + "|" + label + "|" + (link if src == "Direct asset" else "")
                    else n
                )
                tasks.append((score, key, pkg, src, label, kind, arg, link))

            if src == "Direct asset":
                for link in row.get("links", []):
                    queue(link["file"], "github", link, assets.check(link))
            if src == "Mod asset":
                for sub in p.get("assets", []):
                    queue(sub["edition"], "github", sub["asset"], assets.check(sub["asset"]))
            if src == "Project" and "project" in p:
                queue(p.get("projectLabel", p["project"][0]), "project", p["project"])
            if src == "RockMods" and p.get("rock"):
                queue("RockMods", "rock", p["rock"])
            if p.get("terms"):
                for channel in CONFIG.get("channels", []):
                    if src == channel["source"]:
                        queue(channel.get("edition", channel["name"]), "telegram", channel)
    # One scan per eligible channel, regardless of how many apps it covers.
    feeds = {}
    for _, _, pkg, src, label, kind, arg, _ in tasks:
        if kind == "telegram":
            feeds.setdefault(arg["id"], {})[pkg] = CONFIG["apps"][pkg]["terms"]
    scanned = {}
    for _, key, pkg, src, label, kind, arg, link in sorted(
        tasks,
        key=lambda t: (
            jobs.get(t[1], {}).get("next", 0) > time.time(),
            t[0],
            jobs.get(t[1], {}).get("at", 0),
        ),
    ):
        p = CONFIG["apps"].get(pkg, {})
        row = rules[pkg]
        job = jobs.get(key, {})
        fresh = not only and 0 <= time.time() - job.get("success", 0) < 1800
        retry = time.time() < job.get("next", 0)
        prior = old.get(key)
        if remaining() < 6 or retry or (fresh and prior):
            if (
                prior
                and prior.get("sha")
                and permitted(row, src, label, prior["sha"], prior["link"])
                and time.time() - job.get("success", 0) < 14400
                and (CACHE / (prior["sha"] + ".apk")).is_file()
            ):
                if st.get("token") == idx.get("token"):
                    answers[key] = prior
                    continue
            if retry or remaining() < 6:
                issue = (
                    job.get("error", "Check deferred · refresh this app")
                    if retry
                    else "Time budget · refresh this app"
                )
                answers[key] = dict(
                    put(row, src, label, job.get("link", link), "", "pending", issue=issue), pkg=pkg
                )
                continue
        now = int(time.time())
        job.update(at=now, next=now + 180, error="Interrupted · retry after three minutes")
        jobs[key] = job
        save(R / "jobs.json", jobs)
        stage = "listing"
        stamp = ""
        version = ""
        sha = ""
        issue = ""
        try:
            need(shutil.disk_usage(CACHE).free > 1400000000, "low disk space")
            if kind in ("github", "project"):
                if kind == "github":
                    link, stamp, a = acquisition.github(arg, session)
                else:
                    a = projects.release(pkg, {pkg: arg})
                    link, stamp = a["page"], a["stamp"]
                if not permitted(row, src, label, a["sha"], link):
                    job.update(next=0, error="")
                    continue
                stage = "transfer"
                sha = acquisition.fetch(a)
            elif kind == "rock":
                item = acquisition.listing(p)
                link, version = item["link"], item["version"]
                if item["issue"] == "Different edition":
                    issue = "Different edition · verify variant"
                elif (
                    job.get("version") == version
                    and job.get("sha")
                    and (CACHE / (job["sha"] + ".apk")).exists()
                    and not only
                ):
                    sha = job["sha"]
                elif remaining() < 70 and not only:
                    issue = "Browser queued · refresh this app"

                else:
                    stage = "browser"
                    index = job.get("index", int(p.get("mirror", 0)))
                    result = acquisition.browser(item, index, time.monotonic() - start)
                    if re.fullmatch("[0-9a-f]{64}", result):
                        sha = result
                    else:
                        issue = result + " · open Source and import"
                        job["index"] = (index + 1) % 5
            elif kind == "telegram":
                stage = "publisher"
                ident = arg["id"]
                if ident not in scanned:
                    scanned[ident] = {}
                    try:
                        scanned[ident] = channels.releases(arg, feeds[ident])
                    except Exception as ex:
                        scanned[ident] = channels.releases(arg, feeds[ident], False)
                        errors.add(
                            src + " · " + str(ex)
                            if str(ex)
                            in (
                                "cooldown",
                                "daily Telegram budget",
                                "account suspended pending owner review",
                                "account warning",
                                "publisher lookup failed",
                                "channel unavailable",
                            )
                            else src + " · check deferred"
                        )
                item = scanned[ident].get(pkg)
                if not item:
                    if (
                        prior
                        and prior.get("sha")
                        and 0 <= time.time() - job.get("success", 0) < 14400
                        and permitted(row, src, label, prior["sha"], prior["link"])
                    ):
                        # Re-evaluate the stored APK against current device and policy
                        # even when another source or app changed the sync token.
                        item = proof(
                            pkg,
                            row,
                            src,
                            label,
                            prior["link"],
                            prior["sha"],
                            prior["date"],
                            p,
                            ledger,
                        )
                        answers[key] = dict(item, pkg=pkg)
                    job.update(next=0, error="")
                    continue
                link = (
                    "https://t.me/"
                    + ("c/" + str(ident) if arg["name"].isdecimal() else arg["name"])
                    + "/"
                    + str(item["mid"])
                )
                if item["doc"]:
                    stage = "attachment"
                    sha = channels.document(arg, pkg, p, item)
                elif len(item["links"]) == 1:
                    stage = "mirror"
                    if (
                        job.get("link") == link
                        and job.get("sha")
                        and job.get("edit") == item["edited"]
                    ):
                        sha = job["sha"]
                    else:
                        job.pop("sha", None)
                        job["edit"] = item["edited"]
                        result = acquisition.browser(
                            dict(slug="release", mirror=item["links"][0]), 0, time.monotonic() - start
                        )
                        if re.fullmatch("[0-9a-f]{64}", result):
                            sha = result
                        else:
                            issue = result + " · open Source and import"
                else:
                    issue = "Multiple mirrors · choose on Source and import"
            if sha:
                if not permitted(row, src, label, sha, link):
                    job.update(next=0, error="")
                    continue
                stage = "verification"
                result = proof(pkg, row, src, label, link, sha, stamp, p, ledger)
                answers[key] = dict(result, pkg=pkg)
                job.update(success=now, next=0, error="", link=link, sha=sha, version=version)
            else:
                need(False, issue)
        except Exception as exc:
            if isinstance(exc, zipfile.BadZipFile):
                issue = "Archive layout ambiguous · static payload review unavailable"
            reason = issue or (
                str(exc)
                if str(exc)
                in (
                    "cooldown",
                    "account warning",
                    "daily Telegram budget",
                    "account suspended pending owner review",
                    "digest or size mismatch",
                    "split needs complete set",
                    "invalid APK or signature",
                    "low disk space",
                )
                else type(exc).__name__
            )
            issue = stage + " · " + reason[:200] + ("" if issue else " · retry later")
            if (
                not only
                and prior
                and prior.get("sha")
                and time.time() - job.get("success", 0) < 14400
                and token == idx.get("token")
                and stage in ("publisher", "attachment", "listing", "mirror", "browser")
            ):
                answers[key] = dict(
                    prior,
                    evidence=prior["evidence"].split("\nLast retry")[0] + "\nLast retry · " + issue,
                )
            else:
                answers[key] = dict(
                    put(row, src, label, link, version, stage, issue=issue), pkg=pkg
                )
            job.update(
                link=link,
                error=issue,
                next=(
                    0
                    if "Browser queued" in issue
                    else int(time.time()) + (3600 if "verification on" in issue else 300)
                ),
            )
        finally:
            save(R / "jobs.json", jobs)
    if only:
        for key, value in old.items():
            if value["pkg"] != only:
                answers.setdefault(key, value)
    save(R / "results.json", answers)
    save(R / "history.json", ledger)
    out = []
    files = {}
    for o in answers.values():
        pkg = o["pkg"]
        row = rules.get(pkg)
        if not row or not permitted(row, o["source"], o["edition"], o["sha"], o["link"]):
            continue
        if o["source"] == "Direct asset" and not any(
            l["file"] == o["edition"] and assets.check(l) == o["link"] for l in row.get("links", [])
        ):
            continue
        if only and only != pkg:
            continue
        out.append(o)
        if o["sha"]:
            files[o["sha"]] = dict(
                pkg=pkg,
                size=o["size"],
                source=o["source"],
                label=o["edition"],
                link=o["link"],
                at=int(time.time()),
            )
    if only and idx.get("token") == token:
        for sha, info in idx.get("files", {}).items():
            if info["pkg"] != only:
                files.setdefault(sha, info)
    save(INDEX, dict(token=token, files=files))
    return dict(schema=2, token=token, packages=packages, offers=out, errors=sorted(errors))
