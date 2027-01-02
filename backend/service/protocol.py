import subprocess as sp, base64, contextlib, datetime, hashlib, io, json, re, shutil, time, zipfile, tempfile
from pathlib import Path
from common import *
import releases, upstream, assets, metadata, routes, variants, management, discovery

discovery.activate()
from free_links import approved_mirror

providers = ["Telegram", "RockMods", "Other Telegram", "Mod asset", "Project", "Direct asset"]
packages = sorted(CONFIG["apps"])
POLICY = R / "feedback.json"
INDEX = R / "index.json"
TEST = "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc"


def digest(obj):
    return hashlib.sha256(json.dumps(obj, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def effective_policy():
    state=read(POLICY)
    scope={channels.identity(c):c.get("pilotPkg") for c in CONFIG.get("channels",[])}
    for pkg,row in state.get("items",{}).items():
        row["sources"]=[k for k in row["sources"] if not k.startswith("tg:") or
                        k in scope and (not scope[k] or scope[k]==pkg)]
    return state


def accept(req):
    if "releaseTable" in req:
        table=req["releaseTable"]
        need(isinstance(table,list) and 0<len(table)<=128,"release table")
        for rule in table:releases.validate(rule)
        req=dict(req)
        req.pop("releaseTable")
        rows={}
        for pkg,row in req["items"].items():
            if "releaseRule" in row:
                ref=row["releaseRule"]
                need(type(ref)==int and 0<=ref<len(table),"release reference")
                row=dict(row,releaseRule=table[ref])
            rows[pkg]=row
        req["items"]=rows
    need(req.get("schema") == 2 and set(req)-{"device"} == {"schema", "base", "items"}, "version")
    st = effective_policy()
    channelKeys = {channels.identity(c):c.get("pilotPkg") for c in CONFIG.get("channels", [])}
    rules = req["items"]
    need(isinstance(rules, dict) and len(rules) <= len(packages) + 80, "packages")
    for pkg, row in rules.items():
        need(
            re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+", pkg) and len(pkg) <= 220,
            "package",
        )
        links = row.get("links", [])
        need(type(links) == list and len(links) <= 40, "links")
        for link in links:
            assets.check(link)
        need(pkg in packages or set(row["sources"]) <= {"Direct asset"}, "profile")
        need(re.fullmatch("[a-f0-9]{64}|", row.get("signer", "")), "signer")
        need(
            set(row) - variants.FIELDS - {"links", "signer", "individual", "behaviour", "releaseRule"}
            == {"sources", "only", "ignore", "prefer", "skip", "code", "history"},
            "fields",
        )
        variants.validate(row)
        if "releaseRule" in row:releases.validate(row["releaseRule"])
        need(row.get("behaviour","batch") in ("monitor","manual","batch","preload"),"behaviour")
        need(
            isinstance(row["sources"], list)
            and type(row.get("individual", False)) == bool
            and set(row["sources"])
            <= set(providers) | ({k for k,v in channelKeys.items() if not v or v==pkg} if row.get("individual") else set())
            and len(row["sources"]) <= len(providers) + len(channelKeys),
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
    device = req.get("device")
    if device is not None:
        need(isinstance(device,dict) and set(device)=={"sdk","abi"},"device")
        targets.profile("android",device["sdk"],device["abi"])
    activate(device)
    token = digest([rules, target_id()]) if TARGETS.get("active") or device else digest(rules)
    if st.get("token", "") not in (req["base"], token):
        return dict(schema=2, conflict=True, token=st["token"])
    if st.get("token") != token or time.time()-st.get("at",0)>600:
        save(POLICY, dict(token=token, items=rules, device=device, target=target_id(), at=int(time.time())))
    # A policy sync changes the session token. Retain only still-authorised,
    # recent receipts. Never extend their timestamp or trust the old rules.
    index = read(INDEX)
    if st.get("target",target_id()) != target_id():
        save(INDEX,dict(token=token,files={}))
    elif index and index.get("token") != token:
        save(INDEX, revalidate(index, rules, token, int(time.time())))
    return dict(schema=2, token=token, conflict=False)


def revalidate(index, rules, token, now):
    files = {}
    for sha, entry in index.get("files", {}).items():
        row = rules.get(entry["pkg"])
        if not row or not 0 <= now - entry["at"] < 14400:
            continue
        src, label, link = entry["source"], entry["label"], entry["link"]
        if row.get("individual") and src in ("Telegram", "Other Telegram", "RockMods"):
            candidates = [
                c for c in CONFIG.get("channels", [])
                if c["source"] == src and c.get("edition", c["name"]) == label
            ]
            if len(candidates) == 1 and label != "RockMods":
                src, label = channels.identity(candidates[0]), "Broadcast"
            elif src != "RockMods" or candidates:
                continue
        if src == "Direct asset" and not any(
            a["file"] == label and assets.check(a) == link for a in row.get("links", [])
        ):
            continue
        if permitted(row, src, label, sha, link) and variants.allowed(row, entry.get("variant","")):
            files[sha] = dict(entry, source=src, label=label)
    return dict(token=token, files=files)


def permitted(row, src, label, sha="", link=""):
    if src.startswith("tg:") and not any(channels.identity(c)==src for c in CONFIG.get("channels",[])):
        return False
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
        preferred=row["prefer"] == src + "|" + label + "|" + (link if src == "Direct asset" else ""),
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
                        tag + m["pkg"] + " • " + ",".join(m["schemes"]) + " signer " + m["cert"][:16]
                    )
            except Exception:
                notes.append(tag + "signature or structure unverified. Outer verdict is independent.")
        if len(nested) > 2:
            notes.append(str(len(nested) - 2) + " additional embedded files not inspected")
    save(path, dict(notes=notes))
    return notes


def summary(m, fp):
    names = m["names"]
    facts = dict(
        permissions=sorted(
            set(names.get("uses-permission", []) + names.get("uses-permission-sdk-23", []))
        )[:350],
        components=sum(
            len(names.get(k, []))
            for k in ("activity", "activity-alias", "service", "provider", "receiver")
        ),
        schemes=m["schemes"],
        sdk=m["minimum"],
        abi=m["abi"],
        embedded=m["embedded"],
        markers=fp.get("markers", [])[:12],
        versions=fp.get("versions", [])[:5],
    )
    return facts


def annotations():
    # Metadata only, from verified local records. No requests or cache writes.
    rows = []
    receipts = read(R / "post-receipts.json")
    state = effective_policy()
    policy = state.get("items", {})
    index = read(INDEX)
    current = index.get("files", {}) if index.get("token") == state.get("token") else {}
    for v in read(R / "results.json").values():
        sha = v.get("sha")
        # A policy sync can precede the first full scan with individual feeds.
        # Only an exact, still-current receipt can translate the old channel key.
        entry = current.get(sha, {})
        if (entry.get("source", "").startswith("tg:") and v["source"] in providers
                and entry["pkg"] == v["pkg"] and entry["link"] == v["link"]
                and 0 <= time.time() - entry["at"] < 14400):
            v = dict(v, source=entry["source"], edition=entry["label"])
        if (
            not sha
            or v["pkg"] not in policy
            or not permitted(policy[v["pkg"]], v["source"], v["edition"], sha, v["link"])
        ):
            continue
        cache = read(CACHE / (sha + ".sdk" + str(CONFIG.get("sdk", 35)) + ".json"))
        if not cache or cache.get("meta", {}).get("pkg") != v["pkg"]:
            continue
        row = dict(
            sha=sha,
            pkg=v["pkg"],
            source=v["source"],
            link=v["link"],
            facts=summary(cache["meta"], cache["fp"]),
        )
        match = [
            c
            for c in CONFIG.get("channels", [])
            if channels.identity(c) == v["source"]
            or (c["source"] == v["source"] and c.get("edition", c["name"]) == v["edition"])
        ]
        if len(match) == 1:
            c = match[0]
            ref = receipts.get(sha, {})
            row["channel"] = {**(v.get("channel") or {}), **channels.display(c)}
            if (
                ref.get("id") == c["id"]
                and ref.get("pkg") == v["pkg"]
                and v["link"] in ref["row"]["links"]
            ):
                row["channel"] = channels.details(c, ref["row"])
        if len(json.dumps(row)) < 24000:
            rows.append(row)
        if len(rows) >= 150:
            break
    while len(json.dumps(rows)) > 620000:
        rows.pop()
    return rows


def recover_file(st, sha):
    # Renew only a recorded release from a current, permitted mapping.
    # No arbitrary cache reads. The caller rechecks the file before streaming.
    for o in read(R / "results.json").values():
        if o.get("target",target_id()) != target_id(): continue
        if o.get("sha") != sha or o.get("issue") or o.get("stage") != "cached":
            continue
        pkg, source, label, link = o["pkg"], o["source"], o["edition"], o["link"]
        row = st["items"].get(pkg)
        if not row or not permitted(row, source, label, sha, link) or not variants.allowed(row, variants.identity(o)):
            continue
        if source.startswith("tg:") and not any(channels.identity(c)==source for c in CONFIG.get("channels", [])):
            continue
        if source == "Direct asset" and not any(a["file"] == label and assets.check(a)==link for a in row.get("links", [])):
            continue
        if source!="Direct asset" and pkg not in CONFIG["apps"]:
            continue
        return dict(pkg=pkg, source=source, label=label, link=link, size=o["size"], variant=variants.identity(o), at=int(time.time()))
    raise ValueError("release no longer available")


def mirror_file(item, job, link, start, pkg, budget=None):
    need(not item.get("ambiguousHash"), "multiple advertised digests")
    expected = item.get("advertisedSha", "")
    links = list(dict.fromkeys(u for u in item["links"] if approved_mirror(u)))
    need(item.get("freeLinks") == 1 and links, "Free link unconfirmed · wait for a refreshed post")
    if job.get("link") == link and job.get("sha") and job.get("edit") == item["edited"]:
        if (not expected or job["sha"] == expected) and (CACHE / (job["sha"] + ".apk")).is_file():
            return job["sha"], ""
    job.pop("sha", None)
    job["edit"] = item["edited"]
    errors = []
    job["routes"] = errors
    ordered = routes.mirrors(links)
    if not ordered: return "", "Mirrors cooling down · retry later or import"
    revision=digest([link,item["edited"],links])
    previous=set(job.get("mirrorTried",[])) if job.get("mirrorRevision")==revision else set()
    pending=[u for u in ordered if digest(u) not in previous]
    if not pending:
        previous.clear()
        pending=ordered
    job["mirrorRevision"]=revision
    for mirror in pending[:3]:
        host = mirror.split("/")[2]
        try:
            elapsed = time.monotonic()-start
            if budget is not None:
                if budget["browser"]<=0 or elapsed>245:
                    job.setdefault("queuedAt",int(time.time()))
                    return "", "Browser queued · resumes on next check"
                budget["browser"]-=1
            job.pop("queuedAt",None)
            previous.add(digest(mirror))
            job["mirrorTried"]=sorted(previous)
            result = acquisition.browser(dict(slug="release", mirror=mirror), 0, elapsed)
            if re.fullmatch("[0-9a-f]{64}", result):
                if expected and result != expected:
                    result = "digest mismatch"
                elif (meta:=inspect_apk.inspect(result)["meta"])["pkg"] != pkg:
                    result = "package mismatch"
                elif targets.mismatch(meta,CONFIG):
                    result = "incompatible variant"
                else:
                    routes.record(mirror,"tg",host,"verified")
                    job["mirrorTried"]=[]
                    job["mirror"] = mirror
                    return result, ""
        except Exception as exc:
            result = type(exc).__name__
        if not result.startswith(("Browser deferred","Browser unavailable")):
            routes.record(mirror,"tg",host,routes.reason(result))
        errors.append(host + " · " + result[:65])
    return "", " / ".join(errors)


def stream_current(token, sha, out):
    # Read-only grants can stream concurrently. Expiry and quarantine
    # still use the exclusive recovery path below.
    with lease(shared=True):
        discovery.activate()
        st,idx=effective_policy(),read(INDEX)
        obj=idx.get("files",{}).get(sha)
        if not obj or not 0<=time.time()-obj["at"]<14400 or idx.get("token")!=token:
            return False
        row=st["items"].get(obj["pkg"])
        need(st["token"]==token and st.get("target",target_id())==target_id(),"stale")
        need(row and variants.allowed(row,obj.get("variant","")) and row.get("behaviour")!="monitor" and permitted(row,obj["source"],obj["label"],sha,obj["link"]),"excluded")
        f=locate(sha)
        try:checkfile(f,sha,obj["size"])
        except ValueError:return False
        with f.open("rb") as stream:
            shutil.copyfileobj(stream,out,1024*1024)
        return True


def health():
    try:
        last=read(R/"last-check.json")
        return {k:last[k] for k in ("browser","channels","reused","reassessed","deferred","attempted","rows","durationMs")
                if type(last.get(k)) is int and last[k]>=0}
    except (ValueError,OSError,AttributeError):
        return {}


def recover(token, request):
    state, idx = effective_policy(),read(INDEX)
    receipt=idx.get("receipt",{})
    need(token==state.get("token")==idx.get("token") and state.get("target",target_id())==target_id()
         and request==receipt.get("request") and 0<=time.time()-receipt["at"]<300, "expired check")
    answers=read(R/"results.json")
    need(receipt["binding"]==digest([CONFIG,state,answers]),"state changed")
    out=[]
    for key in receipt["keys"]:
        offer=answers[key]
        row=state["items"][offer["pkg"]]
        sha=offer["sha"]
        need(permitted(row,offer["source"],offer["edition"],sha,offer["link"]), "excluded")
        if sha:
            need(variants.allowed(row,offer.get("variant","")) and
                 unchanged(CACHE/(sha+".apk"),sha,offer["size"]), "file changed")
        out.append(offer)
    return dict(schema=2,token=token,packages=packages,offers=out,errors=receipt["errors"],
                channels=channels.directory(),recovered=True)


def brief():
    state=effective_policy()
    return dict(schema=2,smart=2,releaseRules=True,upstream2=True,rock4=True,post4=True,compact=True,recovery=True,limits=limits(),lastCheck=health(),target=target_id(),packages=packages,
                compareInstalled=[pkg for pkg,profile in CONFIG["apps"].items()
                                  if profile.get("baseline") and profile.get("edition")],
                token=state.get("token",""),
                syncCurrent=state.get("target")==target_id() and 0 <= time.time()-state.get("at",0)<600,
                channels=channels.directory(),
                homeLan=CONFIG.get("homeLan",""), homeClient=CONFIG.get("homeClient",""),
                cooldown=max(0,int(read(R/"telegram-budget.json").get("until",0)-time.time())))


def handle(command, out):
    if re.fullmatch("fetch2 [a-f0-9]{64} [a-f0-9]{64}",command):
        if stream_current(*command.split()[1:],out):return
    need((R / "enabled").is_file(), "disabled")
    # A profile ping takes an atomic snapshot even while an acquisition holds the writer lease.
    with contextlib.nullcontext() if command in ("profiles2","profiles3","manage2") else lease(), contextlib.redirect_stdout(
        io.StringIO()
    ):
        discovery.activate()
        if command=="manage2" or re.fullmatch(management.WRITE,command):
            ack="" if command=="manage2" else management.apply(command)
            res=management.status(health(),ack)
            state=effective_policy()
            rules=state.get("items",{})
            jobs=read(R/"jobs.json")
            results=read(R/"results.json")
            res["progress"]=[]
            for key,record in results.items():
                pkg=record["pkg"]
                if (pkg not in rules or record.get("target",target_id())!=target_id() or
                        state.get("target")!=target_id() or not permitted(rules[pkg],record["source"],
                            record["edition"],record["sha"],record["link"])
                        or not variants.allowed(rules[pkg],record.get("variant",""))):
                    continue
                job=jobs.get(key,{})
                res["progress"].append(dict(pkg=pkg,source=record["source"],stage=record["stage"],
                    checked=job.get("at",0),retry=job.get("next",0),queued=bool(job.get("queuedAt"))))
            res["annotations"]=[{k:v[k] for k in ("pkg","link","sha","version","listing")}
                for v in results.values()
                if v.get("source")=="RockMods" and v.get("listing") and v["pkg"] in rules
                and v.get("target",target_id())==target_id() and state.get("target")==target_id()
                and permitted(rules[v["pkg"]],v["source"],v["edition"],v["sha"],v["link"])
                and variants.allowed(rules[v["pkg"]],v.get("variant",""))][:100]
        elif re.fullmatch("upstream2 [A-Za-z0-9_-]{10,12000}",command):
            raw=command.split()[1]
            res=upstream.query(json.loads(base64.urlsafe_b64decode(raw+"="*(-len(raw)%4))))
        elif command in ("profiles2","profiles3"):
            res=brief()
            if command=="profiles2":
                res["annotations"]=annotations()
        elif re.fullmatch("sync2 [A-Za-z0-9_-]{10,48000}", command):
            raw = command[6:]
            res = accept(json.loads(base64.urlsafe_b64decode(raw + "=" * (-len(raw) % 4))))
        elif re.fullmatch(r"post4 [a-f0-9]{64} [a-f0-9]{32} [A-Za-z0-9._]{3,220} [a-f0-9]{64}",command):
            _,token,request,target,post=command.split()
            res=catalog(token,target,request=request,post_key=post)
        elif re.fullmatch(r"rock4 [a-f0-9]{64} [a-f0-9]{32} [A-Za-z0-9._]{3,220}",command):
            _,token,request,target=command.split()
            res=catalog(token,target,request=request,rock_only=True)
        elif re.fullmatch(r"catalog4 [a-f0-9]{64} [a-f0-9]{32}(?: [A-Za-z0-9._]{3,220})?",command):
            _,token,request,*target=command.split()
            res=catalog(token,*target,request=request)
        elif re.fullmatch(r"recover4 [a-f0-9]{64} [a-f0-9]{32}",command):
            res=recover(*command.split()[1:])
        elif re.fullmatch(r"catalog[23] [a-f0-9]{64}(?: [A-Za-z0-9._]{3,220})?", command):
            res = catalog(*command.split()[1:])
        elif re.fullmatch("fetch2 [a-f0-9]{64} [a-f0-9]{64}", command):
            _, token, sha = command.split()
            st = effective_policy()
            idx = read(INDEX)
            need(st.get("target",target_id()) == target_id(), "sync target")
            need(st["token"] == token, "stale")
            if idx.get("token") != token:
                idx = dict(token=token, files={})
            obj = idx["files"].get(sha)
            renew = not obj or not 0 <= time.time() - obj["at"] < 14400
            if renew:
                obj = recover_file(st, sha)
            need(
                0 <= time.time() - obj["at"] < 14400
                and variants.allowed(st["items"][obj["pkg"]],obj.get("variant",""))
                and st["items"][obj["pkg"]].get("behaviour")!="monitor"
                and permitted(st["items"][obj["pkg"]], obj["source"], obj["label"], sha, obj["link"]),
                "unavailable",
            )
            f = locate(sha)
            try:
                checkfile(f, sha, obj["size"])
            except ValueError:
                # Keep changed bytes for diagnosis. Let the next permitted
                # acquisition refill this digest instead of reusing corruption.
                if f.is_file() and not f.is_symlink() and sha256(f) != sha:
                    f.rename(CACHE / (sha+"."+str(time.time_ns())+".invalid"))
                raise
            if renew:
                idx["files"][sha] = obj
                save(INDEX, idx)
            with f.open("rb") as stream:
                shutil.copyfileobj(stream, out, 1024 * 1024)
            return
        else:
            raise ValueError("Unsupported")
        if command.startswith(("catalog4 ","rock4 ","post4 ","recover4 ")):
            res["lastCheck"]=health()
        data = json.dumps(res, ensure_ascii=True, separators=(",", ":")).encode()
        need(len(data) < 1048576, "response too large")
        if command.startswith(("catalog3 ","catalog4 ","rock4 ","post4 ","recover4 ")):
            import gzip
            data=gzip.compress(data,compresslevel=3)
        out.write(data)


import acquisition, channels, inspect_apk, projects


def proof(pkg, row, src, label, link, sha, stamp, profile, ledger):
    need(permitted(row, src, label, sha, link), "not permitted")
    key = digest([pkg, src, label, link if src == "Direct asset" else ""])
    history = ledger.get(key, [])
    prev = next((x["sha"] for x in history if x["sha"] != sha), None)
    inspected=inspect_apk.inspect(sha)
    metadata = inspected["meta"]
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
    m, notes = inspect_apk.comparison(pkg, sha, profile, row, prev, inspected)
    fp = inspected["fp"]
    names = m["names"]
    facts = summary(m, fp)
    verdict = "signature verified"
    if m["embedded"]:
        notes.extend(inspect_nested(locate(sha), sha))
    if m["cert"] == TEST:
        notes.append("Public Android test key · verify publisher independently")
    if row.get("signer") and row["signer"] != m["cert"]:
        verdict = "signer review"
        notes.append("Signer changed · check forward rotation on device")
    verdict = targets.mismatch(m, CONFIG) or verdict
    if sha in [v.split()[-1] for v in row["history"] if v.split()]:
        notes.append("Previously confirmed on this device")
    confirmed = {v.split()[-1] for v in row["history"] if v.split()}
    continued = any(x["sha"] in confirmed and x["cert"]==m["cert"] for x in history)
    if continued:
        notes.insert(0,"Previously installed from this edition · same certificate")
    if history and prev and prev!=sha:
        same = [h for h in history if h["code"]==m["code"] and h["sha"]!=sha]
        if same:
            notes.insert(0,"Repeated build number · different bytes" if len(same)>1 else "Updated file · build number reused")
        elif any(h["version"]==m["version"] and h["code"]<m["code"] for h in history):
            notes.insert(0,"Same display version · Android build increased")
        elif any(h["code"]>m["code"] for h in history):
            notes.insert(0,"Version code below earlier release · check edition")
    if not history or history[0]["sha"] != sha:
        history = [
            dict(sha=sha, code=m["code"], version=m["version"], at=int(time.time()), cert=m["cert"], link=link)
        ] + history[:5]
        ledger[key] = history
    for x in history[1:4]:
        notes.append("Earlier · " + x["version"] + " · " + x["sha"][:12])
    return dict(
        put(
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
        ),
        facts=facts, learned=continued,
    )


def cached_post(pkg, src, label, row, channel, job, profile, ledger):
    """Recover only a recent, attributed download, never a bare file in cache."""
    sha = job.get("sha", "")
    link = job.get("link", "")
    if (not sha or not link.startswith("https://") or job.get("target") != target_id()
            or job.get("termsHash", digest(profile.get("terms"))) != digest(profile.get("terms"))
            or not 0 <= time.time()-job.get("success", 0) < 7*86400
            or not permitted(row, src, label, sha, link)):
        return None
    key = digest([pkg, src, label, ""])
    receipt = next((r for r in ledger.get(key, []) if r["sha"] == sha), None)
    if not receipt or receipt.get("link", link) != link:
        return None
    try:
        f = locate(sha)
    except FileNotFoundError:
        return None
    meta = inspect_apk.inspect(f.stem)["meta"]
    if (meta["pkg"] != pkg or meta["cert"] != receipt["cert"] or meta["code"] != receipt["code"]
            or targets.mismatch(meta, CONFIG)):
        return None
    stamp = datetime.datetime.fromtimestamp(job["success"], datetime.timezone.utc)
    item = proof(pkg, row, src, label, link, sha, stamp.strftime("Cached %Y-%m-%d %H:%M UTC"), profile, ledger)
    item["evidence"] += "\nEarlier verified download · publisher freshness unknown"
    return dict(item, pkg=pkg, channel=job.get("channel") or channels.display(channel))


def identify(offer, state, profile, ledger):
    # The old file can disappear from a rolling feed. Match the installed digest
    # against recorded edition evidence, never against a source preference.
    key = variants.identity(offer)
    offer["variant"] = key
    offer.pop("predecessor", None)
    old = state.get("installedSha")
    if not old or state.get("installedVariant") or old == offer["sha"] or state.get("signer") != offer["cert"]:
        return
    src, label = offer["source"], offer["edition"]
    history = ledger.get(digest([offer["pkg"], src, label, offer["link"] if src=="Direct asset" else ""]), [])
    exact = any(r.get("variant")==key and r["sha"]==old and r["cert"]==offer["cert"] for r in history)
    mapped = (profile.get("baseline")==old and label and label!="Broadcast"
              and profile.get("edition","").casefold()==label.casefold()
              and src in ("RockMods","Mod asset") and not offer.get("channel")
              and not set((offer.get("facts") or {}).get("markers",[])).intersection({"revanced","lspatch","morphe"}))
    if exact or mapped:
        offer["predecessor"] = old


def work_order(tasks, jobs, now):
    # Preserve each app's provider order. Across apps, rotate outstanding
    # listings ahead of fresh work. Never promote a fallback before its site.
    def fallback(t):
        return t[5]=="telegram" and bool(t[6].get("fallbackFor"))
    def key(t):
        j=jobs.get(t[1],{})
        return (j.get("next",0)>now, t[0], t[5]=="rock",
                j.get("browserAt",0) if t[5]=="rock" else 0, j.get("at",0))
    for late in (False, True):
        batch=[t for t in tasks if fallback(t)==late]
        age={}
        for task in batch:
            j=jobs.get(task[1],{})
            if task[5] in ("rock","telegram") and j.get("next",0)<=now:
                queued=j.get("queuedAt") or (j.get("at") if "Browser queued" in j.get("error","") else 0)
                if queued:age[task[2]]=queued
        yield from sorted(batch,key=lambda t:(age.get(t[2],now+1),key(t)))


def listing_only(row,version):
    # Manual comparisons do not need binaries. Batch checks still verify
    # potentially eligible upgrades, never turn a headline into an update.
    if row.get("behaviour")=="preload":
        return False
    if row.get("behaviour")=="manual":
        return True
    return variants.progression(row.get("installedName",""),version or "") in (-1,0)


def post_identity(key,item):
    return digest([key,item["mid"],item["edited"],item.get("doc"),item.get("links"),item.get("advertisedSha")])


def catalog(token, only="", background=False, request=None, rock_only=False,post_key=""):
    st = effective_policy()
    need(st.get("target",target_id()) == target_id(), "sync target")
    need(token == st.get("token") and (not only or only in st["items"]), "stale")
    rules = st["items"]
    if post_key:
        need(only and not background and not rock_only and rules[only].get("behaviour")!="monitor","post unavailable")
    if rock_only:
        need(only and not background and "RockMods" in rules[only]["sources"]
             and rules[only].get("behaviour")!="monitor" and CONFIG["apps"].get(only,{}).get("rock")
             and permitted(rules[only],"RockMods","RockMods"),"source unavailable")
    tasks = []
    identities = {}
    start = time.monotonic()
    errors = set()
    session = {}
    aliases=management.profiles()
    cfg=limits()
    budget={"browser":cfg["browserAttempts"]}
    stats=dict(reused=0,reassessed=0,empty=0,deferred=0,attempted=0)
    jobs = read(R / "jobs.json")
    ledger = read(R / "history.json")
    idx = read(INDEX)
    old = {k:v for k,v in read(R / "results.json").items() if v.get("target",target_id())==target_id()}
    answers = {}

    # A legitimate mirror wait can exceed the entire lightweight listing
    # budget. Charge it against the fixed overall deadline instead, without
    # increasing the attempt cap or leaving a worker running after the request.
    browser_seconds=0
    def remaining():
        elapsed=time.monotonic()-start
        return min(245-elapsed,(65 if only else 80)+browser_seconds-elapsed)

    for pkg, row in rules.items():
        if only and only != pkg:
            continue
        if background and row.get("behaviour")!="preload": continue
        p = CONFIG["apps"].get(pkg, {})
        for n, src in enumerate(row["sources"]):
            if rock_only and src!="RockMods":continue

            def queue(label, kind, arg, link=""):
                if not permitted(row, src, label, link=link):
                    return
                key = digest([pkg, src, label, kind, arg])
                if kind in ("project","github") and row.get("releaseRule"):
                    key=digest([key,row["releaseRule"],row["code"],row.get("installedName")])
                if kind == "telegram":
                    # The numeric ID, never a title or a handle, owns this job.
                    stable = digest([pkg, src, "telegram", arg["id"]])
                    legacy = digest([pkg, arg["source"], arg.get("edition", arg["name"]), kind, arg])
                    if stable not in jobs and legacy in jobs:
                        jobs[stable] = dict(jobs[legacy])
                    if stable not in old and legacy in old:
                        old[stable] = dict(old[legacy], source=src, edition=label)
                    key = stable
                    identities[key] = arg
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
                    if channel.get("pilotPkg") and (not row.get("individual") or pkg!=channel["pilotPkg"]):
                        continue
                    if row.get("individual"):
                        if src == channels.identity(channel):
                            queue("Broadcast", "telegram", channel)
                    elif src == channel["source"]:
                        queue(channel.get("edition", channel["name"]), "telegram", channel)
    if post_key:
        tasks=[t for t in tasks if t[5]=="telegram" and
               (old.get(t[1],{}).get("channel") or {}).get("requestKey")==post_key]
        need(len(tasks)==1,"post changed")
    # One scan per eligible channel, regardless of how many apps it covers.
    feeds = {}
    for _, _, pkg, src, label, kind, arg, _ in tasks:
        if kind == "telegram":
            feeds.setdefault(arg["id"], {})[pkg] = aliases[pkg]
    # Only a configured channel may be a web fallback. Resolve the website first,
    # even when its response is cached, or the fallback has a higher priority.
    def fallback(kind, arg):
        return kind == "telegram" and bool(arg.get("fallbackFor"))

    web = {pkg: key for _, key, pkg, _, _, kind, _, _ in tasks if kind == "rock"}
    def eligible_fallback(pkg):
        if not CONFIG["apps"].get(pkg, {}).get("rock"):
            return True
        primary = answers.get(web.get(pkg))
        return (primary and not primary.get("sha") and primary.get("stage") != "pending"
                and "Browser queued" not in primary.get("issue", ""))

    scanned = {}
    for _, key, pkg, src, label, kind, arg, link in work_order(tasks,jobs,time.time()):
        p = CONFIG["apps"].get(pkg, {})
        if kind=="telegram":
            p=dict(p,terms=aliases[pkg])
        row = rules[pkg]
        if fallback(kind, arg) and not post_key:
            if arg["fallbackFor"] != "RockMods":
                continue
            if not eligible_fallback(pkg):
                continue
            if arg["id"] not in scanned:
                # Exclude successful or deferred apps from a shared fallback lookup too.
                feeds[arg["id"]] = {k: v for k, v in feeds[arg["id"]].items() if eligible_fallback(k)}
        job = jobs.get(key, {})
        if job.get("target",target_id())!=target_id() or (
                kind=="telegram" and job.get("termsHash",digest(p.get("terms")))!=digest(p.get("terms"))):
            job = {}
            old.pop(key,None)
        job["target"]=target_id()
        monitor = row.get("behaviour")=="monitor"
        fresh = (not only or background) and 0 <= time.time() - job.get("success", 0) < cfg["freshSeconds"]
        assessment=digest([row["code"],row.get("signer"),row.get("history"),row["prefer"],p,
                           CONFIG.get("receipts",{}).get(job.get("sha",""))])
        retry = time.time() < job.get("next", 0) and not any(
            reason in job.get("error","") for reason in ("Multiple free mirrors", "browser controls unavailable")
        )
        prior = old.get(key)
        fresh_rock=None
        panel_issue=""
        # An explicit retry must not replay a stale error. Recheck the publisher
        # once per minute, retaining the challenged route's own backoff.
        if (rock_only and retry and remaining()>23 and job.get("error")
                and "rate limit" not in job["error"] and "Interrupted" not in job["error"]
                and time.time()-job.get("panelCheck",0)>=60):
            job["panelCheck"]=int(time.time())
            jobs[key]=job
            try:
                entry=acquisition.listing(p)
                same=(entry.get("revision") and entry["revision"]==job.get("routeRevision"))
                if "verification on" in job["error"] and same and entry.get("packageListed"):
                    before=(prior or {}).get("listing") or {}
                    n=acquisition.retry_panel(entry,before,remaining())
                    if n>job.get("routeCount",5) and job.get("tried"):
                        # Only newly available slots can advance during backoff.
                        job["tried"]=list(range(job["routeCount"]))
                        job["routeCount"]=n
                        fresh_rock=entry
                        retry=False
                    elif n:
                        prior=dict(prior or {},link=entry["link"],version=entry["version"],
                                   listing=dict(acquisition.describe(entry,job,remaining()) or {},
                                                downloadPage=entry.get("downloadPage","")))
                    elif entry.get("downloadPage"):
                        panel_issue="Free download options changed. Check the publisher page."
                elif "verification on" not in job["error"] or entry.get("revision") and not same:
                    fresh_rock=entry
                    retry=False
            except (OSError,ValueError,KeyError,sp.SubprocessError,re.error):
                panel_issue="Could not refresh the publisher page. Retry in a minute."
        if rock_only and (job.get("error","").startswith("listing · Different edition") or
                          re.fullmatch(r"browser · [1-5] · no supported download on zdrive[.]to · open source or retry",job.get("error",""))
                          and job.get("waitRevision",0)<2):
            # One retry after a parser change. Keep provider cooldowns and challenges.
            retry=False
            job["waitRevision"]=2
        if (kind=="rock" and not only and not monitor and not budget["browser"] and prior
                and "Browser queued" in prior.get("issue","") and not prior.get("sha")
                and 0 <= time.time()-job.get("at",0)<min(180,cfg["freshSeconds"])):
            # A repeat scan cannot start this browser. Keep its pending state
            # briefly without another listing request or extending the deferral.
            answers[key]=prior
            stats["deferred"]+=1
            continue
        if remaining() < 6 or retry or (fresh and prior):
            if (
                not monitor and prior
                and prior.get("sha")
                and permitted(row, src, label, prior["sha"], prior["link"])
                and 0 <= time.time() - job.get("success", 0) < 14400
                and prior["sha"]==job.get("sha")
                and unchanged(CACHE/(prior["sha"]+".apk"),prior["sha"],prior["size"])
            ):
                if job.get("assessment")==assessment:
                    answers[key]=prior
                    stats["reused"]+=1
                    continue
                try:
                    result=proof(pkg,row,src,label,prior["link"],prior["sha"],prior["date"],p,ledger)
                    if kind=="rock" and prior.get("listing"):
                        result["listing"]=prior["listing"]
                    if prior.get("manualEdition"):result["manualEdition"]=True
                    if prior.get("releaseInfo"):result["releaseInfo"]=prior["releaseInfo"]
                    if prior.get("channel"):
                        result["channel"]=prior["channel"]
                    answers[key]=dict(result,pkg=pkg)
                    job["assessment"]=assessment
                    stats["reassessed"]+=1
                    continue
                except (ValueError,OSError,zipfile.BadZipFile):
                    pass
            if retry or remaining() < 6:
                if kind=="rock" and not retry and not monitor:
                    job.setdefault("queuedAt",int(time.time()))
                    jobs[key]=job
                stats["deferred"]+=1
                if kind=="telegram" and not monitor and not job.get("error"):
                    try:
                        recovered=cached_post(pkg, src, label, row, arg, job, p, ledger)
                    except (ValueError, OSError, zipfile.BadZipFile):
                        recovered=None
                    if recovered:
                        answers[key]=recovered
                        continue
                issue = (
                    (job.get("error") or "Check deferred · refresh this app")
                    if retry
                    else "Time budget · resumes on next check"
                )
                # Preserve the exact advertised release during backoff. It is
                # evidence for manual import, never proof of an available APK.
                known=job.get("link",link)
                title=""
                stamp=""
                details=None
                if kind=="rock" and not monitor:
                    if prior and not prior.get("sha") and prior.get("link")==known:
                        title=prior.get("version","")
                        stamp=prior.get("date","")
                        details=prior.get("listing")
                    if only and retry and not panel_issue and (not title or not details) and "verification on" in issue and remaining()>16:
                        # Old clients discarded the version. Recover from the
                        # lightweight listing only, with no repeat mirror visit.
                        try:
                            entry=acquisition.listing(p)
                            if (entry["link"]==known and entry["packageListed"] and
                                    entry.get("revision")==job.get("routeRevision")):
                                title=entry["version"]
                                details=acquisition.describe(entry,job,remaining())
                                stamp=""
                        except (OSError,ValueError,KeyError,sp.SubprocessError):
                            pass
                answers[key] = dict(
                    put(row,src,label,known,title,"pending",stamp=stamp,issue=issue),pkg=pkg
                )
                if details:
                    answers[key]["listing"]=details
                if kind=="telegram" and prior and not prior.get("sha") and prior.get("link")==known and prior.get("channel"):
                    answers[key].update(channel=prior["channel"],version=prior.get("version",""),date=prior["date"])
                if panel_issue:
                    answers[key]["issue"]=panel_issue
                continue
        now = int(time.time())
        def checkpoint():
            stats["attempted"]+=1
            job.update(at=now, next=now + 180, error="Interrupted · retry after three minutes")
            jobs[key]=job
            save(R / "jobs.json", jobs)
        # Channel scans have their own durable reservation. An empty match has no
        # per-app external operation and must not rewrite every other job.
        if kind!="telegram":
            checkpoint()
        item = None
        stage = "listing"
        stamp = ""
        version = ""
        sha = ""
        issue = ""
        try:
            need(shutil.disk_usage(CACHE).free > cfg["reserveMiB"]*1048576, "low disk space")
            if kind in ("github", "project"):
                if kind == "github":
                    if row.get("releaseRule"):
                        a=assets.release(arg,session,rolling=assets.can_roll(src,arg,row),row=row)
                        link,stamp=a["page"],a["stamp"]
                    elif assets.can_roll(src, arg, row):
                        a=assets.release(arg,session,rolling=True)
                        link,stamp=a["page"],a["stamp"]
                    else: link, stamp, a = acquisition.github(arg, session)
                else:
                    a = projects.release(pkg, {pkg: arg}, session, row=row) if row.get("releaseRule") else projects.release(pkg, {pkg: arg}, session)
                    link, stamp = a["page"], a["stamp"]
                if not permitted(row, src, label, a["sha"], link):
                    job.update(next=0, error="")
                    continue
                if monitor:
                    answers[key]=dict(put(row,src,label,link,a.get("version",a["name"]),"monitor",stamp=stamp),pkg=pkg)
                    job.update(next=0,error="")
                    continue
                stage = "transfer"
                sha = acquisition.fetch(a)
            elif kind == "rock":
                item = fresh_rock or acquisition.listing(p)
                link, version = item["link"], item["version"]
                if monitor:
                    answers[key]=dict(put(row,src,label,link,version,"monitor"),pkg=pkg)
                    job.update(next=0,error="")
                    job.pop("queuedAt",None)
                    continue
                if item["issue"]=="Different package" or item.get("packageListed") is False:
                    issue = item["issue"]+" · check package mapping"
                    job.pop("queuedAt",None)
                elif (
                    job.get("version") == version
                    and job.get("sha")
                    and item.get("revision") and job.get("listing")==item["revision"]
                    and job.get("profile")==digest(p)
                    and 0 <= time.time()-job.get("fileAt",0)<86400
                    and unchanged(CACHE/(job["sha"]+".apk"),job["sha"])
                ):
                    sha = job["sha"]
                elif item["issue"]=="Different edition" and not rock_only:
                    # No background traffic for other editions. They need an explicit file request.
                    answers[key]=dict(put(row,src,label,link,version,"alternative",
                        issue="Different edition · download for manual review"),pkg=pkg)
                    job.update(error="",next=0,failures=0)
                    job.pop("queuedAt",None)
                    continue
                elif not rock_only and listing_only(row,version):
                    answers[key]=dict(put(row,src,label,link,version,"published",
                        issue="Publisher listing · download to verify"),pkg=pkg)
                    job.update(error="",next=0,failures=0,link=link)
                    job.pop("queuedAt",None)
                    continue
                elif not budget["browser"] or remaining() < 30 and not only:
                    issue = "Browser queued · resumes on next check"
                    job.setdefault("queuedAt",now)

                else:
                    stage = "browser"
                    index = job.get("index", int(p.get("mirror", 0)))
                    failures = []
                    # A slot score aggregated across unrelated sites cannot
                    # overrule failures for this exact release and route.
                    same = job.get("routeRevision")==item.get("revision") and bool(item.get("revision"))
                    seen = job.get("tried",[]) if same else []
                    count = job.get("routeCount",5) if same else 5
                    order=routes.slots(index,seen,count)
                    if len(set(seen).intersection(range(count)))==count:
                        seen=[]
                    deferred=False
                    ref=link+"#"+version
                    while order:
                        current=order[0]
                        elapsed = time.monotonic() - start
                        if (elapsed>245 or (not only and remaining()<25) or not budget["browser"]
                                or routes.needs_full_window(ref,order,285-elapsed)):
                            deferred=True
                            break
                        item.pop("panel",None)
                        item.pop("routeHost",None)
                        item.pop("selectedIndex",None)
                        item["slotOrder"]=order
                        budget["browser"]-=1
                        job.pop("queuedAt",None)
                        job["browserAt"]=int(time.time())
                        job["routeRevision"]=item.get("revision","")
                        job["tried"]=(list(dict.fromkeys(seen+[current])) if current not in seen else [current])
                        job["index"]=(current+1)%5
                        save(R/"jobs.json",jobs)
                        started=time.monotonic()
                        try:
                            result = acquisition.browser(item, current, elapsed)
                        finally:
                            browser_seconds+=time.monotonic()-started
                        if item.get("routeCount"):
                            count=job["routeCount"]=min(5,item["routeCount"])
                        current=item.get("selectedIndex",current)
                        seen=job["tried"]=[i for i in seen+[current] if i<count]
                        order=[i for i in order if i<count and i not in seen]
                        if item.get("routeCount"):
                            order.extend(i for i in range(count) if i not in seen and i not in order)
                        slot = f"rock:{current}"
                        host = item.get("routeHost","")
                        if re.fullmatch("[0-9a-f]{64}", result):
                            try:
                                meta=inspect_apk.inspect(result)["meta"]
                                if meta["pkg"]!=pkg: result="package mismatch"
                                elif targets.mismatch(meta, CONFIG): result="incompatible variant"
                                else:
                                    routes.record(ref,slot,host,"verified")
                                    sha = result
                                    job.update(index=current,tried=[],listing=item.get("revision"),profile=digest(p),fileAt=now)
                                    break
                            except (ValueError,zipfile.BadZipFile):
                                result="invalid APK"
                        if result=="mirror absent":
                            failures.append("Mirror list changed")
                            continue
                        if host or item.get("routeCount"):
                            routes.record(ref,slot,host,routes.reason(result))
                        failures.append(f"{current + 1} · {result[:76]}")
                        job["index"] = (current + 1) % 5
                        if not result.startswith(("owner verification on ", "rate limit", "ad-block prompt", "package mismatch", "invalid APK", "incompatible variant", "unapproved redirect", "missing file on ",
                                                 "no supported download on ", "ZincDrive", "Mirror or control", "Browser time limit", "Browser transfer interrupted", "public download wait")):
                            break
                    job["routes"] = failures
                    if not sha:
                        count=item.get("routeCount",count)
                        if deferred:
                            job.setdefault("queuedAt",int(time.time()))
                            issue="Browser queued · resumes with a fresh time budget"
                        elif failures:
                            issue=" / ".join(failures)[:160]+" · open source or retry"
                        else:
                            job.setdefault("queuedAt",int(time.time()))
                            issue="Browser queued · resumes on next check"
            elif kind == "telegram":
                stage = "publisher"
                ident = arg["id"]
                if ident not in scanned:
                    scanned[ident] = {}
                    try:
                        scanned[ident] = channels.releases(arg, feeds[ident], not background and not post_key)
                    except Exception as ex:
                        scanned[ident] = channels.releases(arg, feeds[ident], False)
                        errors.add(
                            channels.display(arg)["name"] + " · " + str(ex)
                            if str(ex)
                            in (
                                "cooldown",
                                "daily Telegram budget",
                                "account suspended pending owner review",
                                "account warning",
                                "publisher lookup failed",
                                "channel unavailable",
                            )
                            else channels.display(arg)["name"] + " · check deferred"
                        )
                item = scanned[ident].get(pkg)
                if post_key and (not item or post_identity(key,item)!=post_key):
                    item=None
                    answers[key]=dict(put(row,src,label,"","","listing",issue="Post changed. Check this app again."),pkg=pkg)
                    continue
                if not item:
                    stats["empty"]+=1
                    if not prior and not job.get("sha"):
                        continue
                    recovery = None if monitor else cached_post(pkg, src, label, row, arg, job, p, ledger)
                    if recovery:
                        answers[key] = recovery
                    elif (
                        not monitor and prior
                        and prior.get("sha")
                        and 0 <= time.time() - job.get("success", 0) < 7 * 86400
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
                        answers[key] = dict(
                            item, pkg=pkg, channel=prior.get("channel") or channels.display(arg)
                        )
                    job.update(next=0, error="")
                    continue
                checkpoint()
                link = channels.post(arg, item["mid"])
                stamp = datetime.datetime.fromtimestamp(
                    item.get("published", item["edited"]), datetime.timezone.utc
                ).strftime("%Y-%m-%d %H:%M UTC")
                if monitor:
                    answers[key]=dict(put(row,src,label,link,item.get("advertisedVersion",""),"monitor",stamp=stamp),pkg=pkg)
                    job.update(next=0,error="")
                    continue
                version=item.get("advertisedVersion","")
                if not post_key and listing_only(row,version) and not (
                    prior and prior.get("sha") and prior.get("link")==link and
                    (prior.get("channel") or {}).get("requestKey")==post_identity(key,item)):
                    answers[key]=dict(put(row,src,label,link,version,"published",stamp=stamp,
                                     issue="Publisher post · download to verify"),pkg=pkg)
                    job.update(error="",next=0,failures=0,link=link)
                    continue
                if item["doc"]:
                    stage = "attachment"
                    sha = channels.document(arg, pkg, p, item)
                elif item["links"]:
                    stage = "mirror"
                    started=time.monotonic()
                    try:
                        sha, issue = mirror_file(item, job, link, start, pkg, budget)
                    finally:
                        browser_seconds+=time.monotonic()-started
                    if sha and job.get("mirror"):
                        item = dict(item, location=job["mirror"])
                else:
                    issue = "No eligible free mirror"
                if sha and item.get("advertisedSha"):
                    need(sha == item["advertisedSha"], "digest or size mismatch")
            if sha:
                if not permitted(row, src, label, sha, link):
                    job.update(next=0, error="")
                    continue
                stage = "verification"
                result = proof(pkg, row, src, label, link, sha, stamp, p, ledger)
                answers[key] = dict(result, pkg=pkg)
                if kind in ("project","github") and a.get("releaseInfo"):
                    meta=a["releaseInfo"]
                    if variants.progression(meta["version"],result.get("version",""))==0:
                        answers[key]["releaseInfo"]=dict(meta,version=result["version"])
                    else:
                        answers[key]["issue"]="Manifest and release version disagree"
                        answers[key]["releaseInfo"]=dict(meta,blocked=answers[key]["issue"])
                job["failures"]=0
                job.pop("panelCheck",None)
                job.pop("queuedAt",None)
                job.update(success=now, next=0, error="", link=link, sha=sha, version=version,assessment=assessment)
                if kind=="telegram":
                    job["termsHash"]=digest(p.get("terms"))
                    job.pop("channel",None)
            else:
                need(False, issue)
        except Exception as exc:
            if isinstance(exc, zipfile.BadZipFile):
                issue = "Archive layout ambiguous · static payload review unavailable"
            if "Browser queued" not in issue:
                job["failures"]=job.get("failures",0)+1
            reason = issue or (
                str(exc)
                if str(exc)
                in (
                    "cooldown",
                    "account warning",
                    "daily Telegram budget",
                    "account suspended pending owner review",
                    "digest or size mismatch",
                    "file changed",
                    "split needs complete set",
                    "invalid APK or signature",
                    "low disk space",
                    "Free link unconfirmed · wait for a refreshed post",
                    "multiple advertised digests",
                    "Select a compatible project asset",
                    "No compatible release under current rules",
                    "Exact or unique versioned asset unavailable",
                )
                else type(exc).__name__
            )
            issue = stage + " · " + reason[:200] + ("" if issue else " · retry later")
            if (
                prior
                and not monitor and prior.get("sha")
                and 0 <= time.time() - job.get("success", 0) < 7 * 86400
                and unchanged(CACHE / (prior["sha"] + ".apk"),prior["sha"],prior["size"])
                and permitted(row, src, label, prior["sha"], prior["link"])
                and token == idx.get("token")
                and stage in ("publisher", "attachment", "listing", "mirror", "browser")
            ):
                answers[key] = dict(
                    prior,
                    evidence=prior["evidence"].split("\nLast retry")[0] + "\nLast retry · " + issue,
                )
            else:
                answers[key] = dict(put(row, src, label, link, version, stage, issue=issue), pkg=pkg)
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
            if (kind=="rock" and item and key in answers and answers[key].get("link")==item["link"]
                    and (not answers[key].get("sha") or sha==answers[key]["sha"] and job.get("listing")==item.get("revision"))):
                # Attach only the exact checked release. A failed newer listing must
                # never relabel a previously verified fallback APK.
                if item.get("issue")=="Different edition":answers[key]["manualEdition"]=True
                info=acquisition.describe(item,job,remaining() if not monitor else 0)
                if info:
                    answers[key]["listing"]=dict(info,downloadPage=item.get("downloadPage",""))
            if kind == "telegram" and key in answers and not answers[key].get("channel"):
                answers[key]["channel"] = (
                    channels.details(arg, item)
                    if isinstance(item, dict) and item.get("mid")
                    else channels.display(arg)
                )
            if (kind=="telegram" and key in answers and isinstance(item,dict) and item.get("mid")
                    and answers[key].get("link")==channels.post(arg,item["mid"])):
                answers[key]["channel"]["requestKey"]=post_identity(key,item)
            if key in jobs and (job.get("success")==now or kind!="telegram"):
                save(R / "jobs.json", jobs)
    refs=read(R / "post-receipts.json")
    for k, ch in identities.items():
        if k not in answers:
            continue
        offer = answers[k]
        ref = refs.get(offer.get("sha", ""), {})
        if (ref.get("id") == ch["id"] and ref.get("pkg") == offer["pkg"]
                and offer["link"] in ref["row"]["links"]):
            offer["channel"] = channels.details(ch, ref["row"])
        else:
            offer["channel"] = {**(offer.get("channel") or {}), **channels.display(ch)}
    if only:
        for key, value in old.items():
            if value["pkg"] != only or rock_only and value["source"]!="RockMods" or post_key:
                answers.setdefault(key, value)
    for key,offer in answers.items():
        state = rules.get(offer["pkg"], {})
        if offer.get("sha"):
            identify(offer, state, CONFIG["apps"].get(offer["pkg"],{}), ledger)
            src, label = offer["source"], offer["edition"]
            history = ledger.get(digest([offer["pkg"], src, label, offer["link"] if src=="Direct asset" else ""]), [])
            for record in history:
                if record["sha"] == offer["sha"] and "variant" not in record:
                    record["variant"] = offer["variant"]
            if key in identities and jobs.get(key,{}).get("sha")==offer["sha"] and offer.get("channel"):
                jobs[key]["channel"] = offer["channel"]
            # A preference can change offline. Transmit the file assessment
            # separately so the phone can immediately apply its latest rules.
            if state.get("installedName"):
                offer["eligibility"] = variants.classify(state, offer, TEST, preferences=False)
                offer["decision"] = variants.classify(state, offer, TEST)
                if (offer["source"]=="RockMods" and not offer.get("channel")
                        and CONFIG["apps"].get(offer["pkg"],{}).get("requireEdition")
                        and offer.get("manualEdition") and state.get("installedVariant")!=offer.get("variant")):
                    for field in ("eligibility","decision"):
                        if offer[field]=="Upgrade":offer[field]="Alternative"
                if offer["decision"]=="Upgrade" and not releases.permits(state,offer):
                    offer["decision"]="Alternative"
            else:
                offer.pop("eligibility", None)
                offer.pop("decision", None)
        if not offer.get("sha") and state.get("installedName") and offer.get("stage")!="monitor":
            offer["decision"]=offer["eligibility"]=variants.classify(state,offer,TEST)
        if not only or offer["pkg"]==only:
            offer["target"]=target_id()
        if offer.get("source")=="RockMods":
            offer.pop("retryAfter",None)
            if not offer.get("sha") and jobs.get(key,{}).get("next",0)>time.time():
                offer["retryAfter"]=jobs[key]["next"]
        offer["failures"]=jobs.get(key,{}).get("failures",0)
        offer["lastSuccess"]=jobs.get(key,{}).get("success",0)
    save_changed(R / "jobs.json", jobs)
    save_changed(R / "results.json", answers)
    save_changed(R / "history.json", ledger)
    out = []
    files = {}
    keys=[]
    deferred=0
    for key,o in answers.items():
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
        if o["sha"] and not variants.allowed(row,o.get("variant","")):
            continue
        # Unattempted checks have no release to review. Keep real listings,
        # actionable failures and detailed targeted responses.
        if (request and not only and o["stage"]=="pending" and not o["sha"]
                and not o.get("link") and o["issue"].startswith("Time budget")):
            deferred+=1
            continue
        keys.append(key)
        out.append(o)
        if o["sha"] and row.get("behaviour")!="monitor":
            files[o["sha"]] = dict(
                pkg=pkg,
                size=o["size"],
                variant=o.get("variant",""),
                source=o["source"],
                label=o["edition"],
                link=o["link"],
                at=int(time.time()),
            )
            previous=idx.get("files",{}).get(o["sha"])
            if (idx.get("token")==token and previous and 0<=time.time()-previous["at"]<7200 and
                    dict(previous,at=files[o["sha"]]["at"])==files[o["sha"]]):
                files[o["sha"]]=previous
    if only and idx.get("token") == token:
        for sha, info in idx.get("files", {}).items():
            if info["pkg"] != only:
                files.setdefault(sha, info)
    if deferred:
        errors.add(f"{deferred} source checks deferred by time limit. Pending work resumes on the next check.")
    stats.update(browser=cfg["browserAttempts"]-budget["browser"],channels=len(scanned),rows=len(out))
    if not only:
        import listings
        try:
            stats["discardedBytes"]=listings.tidy(cfg)
        except OSError:
            errors.add("Temporary cache cleanup deferred")
    index=dict(token=token,files=files)
    if request:
        # Recreate only the returned rows. Never copy APKs, extend fetch
        # grants, repeat external reads or serve a different caller's result.
        index["receipt"]=dict(request=request,at=int(time.time()),keys=keys,
                              errors=sorted(errors),binding=digest([CONFIG,st,answers]))
    save_changed(INDEX,index)
    stats["durationMs"]=round((time.monotonic()-start)*1000)
    save_changed(R/"last-check.json",stats)
    return dict(
        schema=2,
        token=token,
        packages=packages,
        offers=out,
        errors=sorted(errors),
        channels=channels.directory(),
    )
