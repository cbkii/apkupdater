"""Runs as the Telegram account owner. Only release coordinates or APK bytes leave this process."""

import asyncio, contextlib, fcntl, os, sys, json, re, logging, time, hashlib
from pathlib import Path
from telethon import TelegramClient, types, errors

# Embedded adapters may execute this module in memory without a file path.
sys.path.insert(0, str(Path(__file__).resolve().parent) if "__file__" in globals() else "/usr/lib/apkupdater")
from free_links import message_links, release_fields


def suspended(name):
    return bool(
        re.search(
            "authkey|sessionrevoked|deactivated|phone.*banned|peerflood|frozen|account.*restrict|unauthorized|userrestricted",
            name,
            re.I,
        )
    )


def describe(msg, target, terms):
    if (
        not isinstance(msg, types.Message)
        or not msg.post
        or msg.out
        or msg.ttl_period
        or msg.noforwards
        or msg.via_bot_id
        or not isinstance(msg.peer_id, types.PeerChannel)
        or msg.peer_id.channel_id != target.id
    ):
        return
    forward = msg.fwd_from
    origin = getattr(forward, "from_id", None)
    if forward and (
        not isinstance(origin, types.PeerChannel) or not getattr(forward, "channel_post", None)
    ):
        return
    if not 0 <= time.time() - msg.date.timestamp() < 180 * 86400:
        return
    filename = (msg.file.name or "") if msg.file else ""
    text = (msg.message or "")[:2500] + " " + filename
    if re.search(r"(?i)\b(sponsored|advertisement|giveaway|casino)\b", text):
        return
    hits = [
        pkg
        for pkg, aliases in terms.items()
        if any(
            re.search(r"(?<![a-z0-9])" + re.escape(a) + r"(?![a-z0-9])", text, re.I)
            for a in aliases
            if len(a) >= 3
        )
    ]
    if len(hits) != 1:
        return
    pkg = hits[0]
    links, mirrors = message_links(msg, types.MessageEntityTextUrl)
    packages = {
        m for u in links for m in re.findall(r"play\.google\.com/store/apps/details\?id=([\w.]+)", u)
    }
    if packages and packages != {pkg}:
        return
    doc = msg.document
    apk = bool(doc and filename.lower().endswith(".apk") and 65536 < doc.size <= 314572800)
    if not (apk or mirrors):
        return
    # Only structured release labels and channel coordinates leave the account process.
    labels = re.findall(
        r"(?i)\b(?:revanced(?: extended)?|morphe|mod(?:ded)?|premium|vip|pro|plus|arm7|universal|arm64(?:-v8a)?|beta|stable|lite|extended|patched)\b",
        text,
    )
    return pkg, dict(
        published=int(msg.date.timestamp()),
        advertised=" · ".join(dict.fromkeys(x.lower() for x in labels))[:100],
        origin="tg:" + str(origin.channel_id) if forward else "",
        originalMid=getattr(forward, "channel_post", 0) or 0,
        mid=msg.id,
        edited=int((msg.edit_date or msg.date).timestamp()),
        doc=doc.id if apk else 0,
        size=doc.size if apk else 0,
        links=mirrors[:3],
        freeLinks=1,
        **release_fields(text),
    )


async def process(client, req):
    name = req["channel"]
    known = {}

    def record(channel):
        title = " ".join(str(getattr(channel, "title", "") or "").split())[:90]
        username = str(getattr(channel, "username", "") or "")
        known["tg:" + str(channel.id)] = dict(
            title="".join(c for c in title if c.isprintable()),
            username=username if re.fullmatch("[a-zA-Z0-9_]{4,40}", username) else "",
        )

    if name.isdecimal():
        # A bare positive integer is ambiguous. Resolve only our approved broadcast
        # from membership metadata. Do not join, import contacts or query another peer.
        if int(name) != req["id"]:
            return {"error": "publisher changed"}
        target = None
        async for dialog in client.iter_dialogs(limit=400, ignore_migrated=True):
            if (
                dialog.is_channel
                and dialog.entity.id in req.get("approved", [])
                and getattr(dialog.entity, "broadcast", False)
            ):
                record(dialog.entity)
            if dialog.is_channel and dialog.entity.id == req["id"]:
                target = dialog.entity
                break
        if target is None:
            return {"error": "channel unavailable"}
    else:
        target = await client.get_entity(name)
    if (
        not isinstance(target, types.Channel)
        or not target.broadcast
        or target.id != req["id"]
        or (not name.isdecimal() and (target.username or "").lower() != name.lower())
        or any(getattr(target, k, False) for k in ("scam", "fake", "restricted", "noforwards"))
    ):
        return {"error": "publisher changed"}
    record(target)
    terms = req["terms"]
    if "receipt" in req:
        # Resolve one prior mirror receipt. A time match alone never assigns a post.
        import datetime

        rec = req["receipt"]
        dt = datetime.datetime.fromtimestamp(rec["at"] + 1, datetime.timezone.utc)
        async for msg in client.iter_messages(target, limit=3, offset_date=dt):
            if int(msg.date.timestamp()) != rec["at"]:
                continue
            hit = describe(msg, target, terms)
            if hit and hit[0] == rec["pkg"] and rec["link"] in hit[1]["links"]:
                return dict(receipt=hit[1], channels=known)
        return dict(receipt=None, channels=known)
    if "item" in req:
        item = req["item"]
        msg = await client.get_messages(target, ids=item["mid"])
        hit = describe(msg, target, terms)
        if (
            not hit
            or hit[0] != req["pkg"]
            or not item["doc"]
            or any(hit[1].get(k) != v for k, v in item.items())
        ):
            return {"error": "release changed"}
        count = 0
        async for block in client.iter_download(msg.document, request_size=524288):
            count += len(block)
            if count > item["size"]:
                raise ValueError()
            sys.stdout.buffer.write(block)
        sys.stdout.buffer.flush()
        return {"sent": count == item["size"]}
    rows = {}
    origins = []
    cursor = req.get("cursor", 0)
    high = cursor
    # Overlap a few posts for edits. Advance only across a contiguous page.
    async for msg in client.iter_messages(
        target, min_id=max(0, cursor - 6), reverse=bool(cursor), limit=60
    ):
        high = max(high, msg.id)
        # A forwarded post may identify another channel. Never contact that peer.
        hit = describe(msg, target, terms)
        if hit and hit[1].get("origin"):
            r=hit[1]
            peer=getattr(getattr(msg,"forward",None),"chat",None)
            handle=""
            if (isinstance(peer,types.Channel) and "tg:"+str(peer.id)==r["origin"] and peer.broadcast
                    and not any(getattr(peer,k,False) for k in ("scam","fake","restricted","noforwards"))):
                handle=peer.username or ""
            origins.append(dict(pkg=hit[0],origin=r["origin"],originalMid=r["originalMid"],
                                handle=handle,published=r["published"],doc=bool(r.get("doc"))))
        if hit and hit[1]["mid"] > rows.get(hit[0], {}).get("mid", 0):
            rows[hit[0]] = hit[1]
    return dict(cursor=high, rows=rows, channels=known, **({"origins":origins} if origins else {}))


async def protect(client, req):
    try:
        return await process(client, req)
    except errors.FloodError as e:
        return dict(
            error="account warning" if suspended(type(e).__name__) else "cooldown",
            seconds=max(3600, getattr(e, "seconds", 0) or 0),
        )
    except Exception as e:
        if suspended(type(e).__name__):
            return dict(error="account warning")
        if isinstance(e, (ValueError, LookupError)):
            return dict(error="publisher lookup failed")
        return dict(error="channel unavailable")


async def standard(base, req):
    data = json.loads((base / "client.json").read_bytes())
    c = TelegramClient(
        str(base / "client"),
        data["api_id"],
        data["api_hash"],
        receive_updates=False,
        auto_reconnect=False,
        connection_retries=0,
        request_retries=0,
        flood_sleep_threshold=0,
        raise_last_call_error=True,
    )
    try:
        await c.connect()
        if not await c.is_user_authorized():
            return dict(error="account warning")
        return await protect(c, req)
    finally:
        await c.disconnect()


def main(adapter=None):
    logging.disable(logging.CRITICAL)
    os.umask(0o077)
    req = json.load(sys.stdin)
    try:
        if adapter:
            result = adapter(lambda c: protect(c, req), 90)
        else:
            base = Path.home() / ".config/apkupdater-telegram"
            with (base / "owner.lock").open("a") as f:
                fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
                result = asyncio.run(asyncio.wait_for(standard(base, req), 90))
    except errors.FloodError as e:
        result = dict(
            error="account warning" if suspended(type(e).__name__) else "cooldown",
            seconds=getattr(e, "seconds", 0),
        )
    except Exception as e:
        result = dict(error="unavailable", reason=type(e).__name__)
    if suspended(result.get("reason", "")) or result.get("error") in (
        "check account",
        "owner sign-in required",
    ):
        result = dict(error="account warning")
    print(json.dumps(result), file=sys.stderr)


if __name__ == "__main__":
    main()
