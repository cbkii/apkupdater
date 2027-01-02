import os, sys, tempfile, json, hashlib, unittest, io, zipfile
from pathlib import Path
from unittest.mock import patch

temp = tempfile.TemporaryDirectory()
root = Path(temp.name)
os.environ["APKUPDATER_HOME"] = str(root)
sys.path.insert(0, str(Path(__file__).resolve().parent / "service"))
import protocol as p, channels, assets, metadata, inspect_apk, fingerprint, acquisition
from common import CACHE, save, read

CACHE.mkdir()
(root / "enabled").touch()
pkg = "org.example.Fixture"
spec = dict(repo="example/releases", tag="all", file="release.apk")
p.packages = [pkg]
p.CONFIG["apps"] = {pkg: {"assets": [dict(edition="Test", asset=spec)], "terms": ["Example"]}}


class Tests(unittest.TestCase):
    def test_reindex_does_not_bypass_exclusion_or_expiry(self):
        entry = dict(at=100, pkg=pkg, source="Telegram", label="release1", link="https://example.org")
        channel = dict(name="release1", id=12345, source="Telegram")
        with patch.dict(p.CONFIG, channels=[channel]):
            def refresh(now):
                return p.revalidate(dict(files={"sha": entry}), {pkg: self.row}, "new", now)["files"]
            self.row.update(individual=True, sources=["tg:12345"])
            self.assertEqual(refresh(101)["sha"]["source"], "tg:12345")
            self.assertEqual(refresh(101)["sha"]["at"], 100)
            self.assertFalse(refresh(14500))
            self.row["ignore"] = ["tg:12345|Broadcast|"]
            self.assertFalse(refresh(101))
            self.row.update(ignore=[], sources=["Telegram"])
            self.assertFalse(refresh(101))

    def test_channel_switches(self):
        a = dict(name="release1", id=12345, source="Telegram")
        b = dict(name="release2", id=12346, source="Telegram")
        with patch.dict(p.CONFIG, channels=[a, b]):
            self.row.update(individual=True, sources=["tg:12346"])
            token = self.sync()["token"]
            with patch.object(channels, "releases", return_value={}) as req:
                p.catalog(token)
                self.assertEqual([call.args[0]["id"] for call in req.call_args_list], [12346])
            self.row["sources"] = []
            token = self.sync(token)["token"]
            with patch.object(channels, "releases", return_value={}) as req:
                p.catalog(token)
                req.assert_not_called()
            self.row["sources"] = ["tg:99999"]
            with self.assertRaises(ValueError):
                self.sync(token)

    def test_post_identity(self):
        channel = dict(id=98765, name="98765", source="Other Telegram")
        with patch.dict(channels.CONFIG, channels=[channel]):
            self.assertEqual(channels.post(channel, 55), "https://t.me/c/98765/55")
            channels.remember(dict(channels={"tg:98765": dict(title="Renamed", username="new_title")}))
            self.assertEqual(channels.post(channel, 55), "https://t.me/new_title/55")
            self.assertEqual(channels.display(channel)["key"], "tg:98765")
            self.assertEqual(channels.display(channel)["name"], "Renamed")

    def setUp(self):
        for name in root.glob("*.json"):
            name.unlink()
        self.row = dict(
            sources=["Mod asset"], only="", ignore=[], prefer="", skip=[], code=1, history=[]
        )

    def sync(self, base=""):
        return p.accept(dict(schema=2, items={pkg: self.row}, base=base))

    def test_slow_transfer_budget(self):
        with patch.dict(acquisition.CONFIG, browserPython="python3"), patch.object(
            acquisition.sp, "run"
        ) as run:
            run.return_value.returncode = 0
            run.return_value.stdout = "a" * 64
            for elapsed, expected in ((0, 260), (75, 210)):
                self.assertEqual(acquisition.browser({}, 0, elapsed), "a" * 64)
                opts = run.call_args.kwargs
                self.assertEqual(json.loads(opts["input"])["transferLimit"], expected)
                self.assertEqual(opts["timeout"], expected + 5)
                self.assertLess(elapsed + opts["timeout"], 330)
            self.assertIn("deferred", acquisition.browser({}, 0, 280))
            self.assertEqual(run.call_count, 2)


    def test_free_links(self):
        from types import SimpleNamespace as Obj
        from free_links import message_links
        from browser import permitted

        class Entity:
            pass
        allowed = "https://uploadrar.com/public12"
        denied = "https://upfilesgo.com/hidden12"
        play = "https://play.google.com/store/apps/details?id=org.example.App"
        ent = Entity()
        ent.url = denied
        ent.offset = 3  # supplementary emoji + space in Telegram UTF-16 units
        ent.length = 3
        msg = Obj(message="😀 VIP\n" + play, entities=[ent],
                  buttons=[[Obj(text="Free download",url=allowed)]])
        refs, links = message_links(msg, Entity)
        self.assertIn(play, refs)
        self.assertEqual(links,[allowed])
        for text in ["VIP", "PReMiUM link", "Google Play", "Play Store", "V.I.P.",
                     "ＶＩＰ", "Paid download", "Members only"]:
            msg = Obj(message="Example Premium edition",entities=[],
                      buttons=[[Obj(text=text,url=denied), Obj(text="Download",url=allowed)]])
            self.assertEqual(message_links(msg,Entity)[1],[allowed])
            msg = Obj(message=text+"\n"+denied,entities=[],buttons=[])
            self.assertEqual(message_links(msg,Entity)[1],[])
        for url in [play, "market://details?id=a", "https://vip.rockmods.net/a",
                    "https://www.rockmods.net/%2570remium",
                    "https://rockmods.net/?next=https%3A%2F%2Fplay.google.com",
                    "https://rockmods.net@play.google.com/a", "http://uploadrar.com/a",
                    "https://uploadrar.com:bad/a"]:
            self.assertFalse(permitted(url),url)
        self.assertTrue(permitted(allowed))

    def test_rock_fallback(self):
        channel = dict(id=12345,name="example1",source="RockMods",fallbackFor="RockMods")
        self.row.update(individual=True,sources=["tg:12345","RockMods"])
        listing = dict(link="https://www.rockmods.net/apps/test", version="5",issue="")
        data = {pkg:dict(terms=["Example"],rock="example")}
        with patch.dict(p.CONFIG,channels=[channel],apps=data), \
             patch.object(acquisition,"listing",return_value=listing), \
             patch.object(acquisition,"browser",return_value="a"*64) as browser, \
             patch.object(channels,"releases",return_value={}) as read_feed, \
             patch.object(p,"proof",return_value=dict(p.put(self.row,"RockMods","RockMods",
                          listing["link"],"5","cached",sha="a"*64,size=2))):
            token=self.sync()["token"]
            p.catalog(token,pkg)
            browser.assert_called_once()
            read_feed.assert_not_called()
            browser.return_value="no free compatible control before deadline"
            p.catalog(token,pkg)
            read_feed.assert_called_once()
            # Disabling the channel blocks future fallback lookups.
            self.row.update(sources=["RockMods"])
            p.catalog(self.sync(token)["token"],pkg)
            read_feed.assert_called_once()

    def test_legacy_mirror_requires_label_check(self):
        channel=dict(id=12345,name="example1",source="Telegram")
        self.row.update(individual=True,sources=["tg:12345"])
        item=dict(mid=5,edited=21,doc=0,links=["https://uploadrar.com/public12"])
        with patch.dict(p.CONFIG,channels=[channel]), \
             patch.object(channels,"releases",return_value={pkg:item}), \
             patch.object(acquisition,"browser",return_value="missing file") as browser:
            token=self.sync()["token"]
            offer=p.catalog(token,pkg)["offers"][0]
            self.assertIn("Free link unconfirmed",offer["issue"])
            browser.assert_not_called()
            save(root/"jobs.json",{})
            item["freeLinks"]=1
            p.catalog(token,pkg)
            browser.assert_called_once()


    def test_versioned_premium_post(self):
        from types import SimpleNamespace as Obj
        from free_links import message_links, release_fields
        class Entity(Obj): pass
        links = ["https://uploadrar.com/free12","https://upfilesgo.com/free22"]
        text = ("🎓 Example 6.109.5 build 2520 Premium\narm7+arm64 219.8 MB\nSHA-256: " +
                "b"*64 + "\nUploadrar · Upfilesgo\nVIP only")
        def entity(title,link):
            offset = len(text[:text.index(title)].encode("utf-16-le"))//2
            return Entity(offset=offset,length=len(title),url=link)
        msg=Obj(message=text,entities=[entity("Uploadrar",links[0]),entity("Upfilesgo",links[1]),
                entity("VIP only","https://uploadrar.com/paid123")],buttons=[])
        self.assertEqual(message_links(msg,Entity)[1],links)
        facts=release_fields(text)
        self.assertEqual([facts[k] for k in ("advertisedVersion","build","architectures","advertisedMB","advertisedSha")],
                         ["6.109.5","2520",["arm7","arm64"],"219.8","b"*64])
        job={}
        with patch.object(acquisition,"browser",side_effect=["a"*64,"b"*64]) as fetch, \
             patch.object(inspect_apk,"inspect",return_value={"meta":{"pkg":pkg}}):
            chosen,_=p.mirror_file(dict(facts,edited=2,links=links,freeLinks=1),job,"post",p.time.monotonic(),pkg)
            self.assertEqual(chosen,"b"*64)
            self.assertEqual(job["mirror"],links[1])
            self.assertEqual(fetch.call_count,2)
            self.assertIn("digest mismatch",job["routes"][0])

    def test_recover_current_record_only(self):
        token=self.sync()["token"]
        content=b"verified"
        sha=hashlib.sha256(content).hexdigest()
        (CACHE/(sha+".apk")).write_bytes(content)
        cmd=f"fetch2 {token} {sha}"
        with self.assertRaises(ValueError):
            p.handle(cmd,io.BytesIO())
        row=dict(pkg=pkg,sha=sha,stage="cached",source="Mod asset",edition="Test",link="",size=len(content))
        save(root/"results.json",{"a":row})
        sink=io.BytesIO()
        p.handle(cmd,sink)
        self.assertEqual(sink.getvalue(),content)
        self.row["skip"]=[sha]
        new=self.sync(token)["token"]
        for t in (token,new):
            with self.assertRaises(ValueError):
                p.handle(f"fetch2 {t} {sha}",io.BytesIO())

    def test_roll(self):
        url = "https://api.github.com/repos/example/releases/releases/tags/all"
        file = dict(
            name="release.apk",
            id=2,
            state="uploaded",
            size=800000,
            updated_at="2026-01-01",
            digest="sha256:" + "a" * 64,
        )
        data = {url: dict(tag_name="all", draft=False, assets=[file])}
        one = assets.release(spec, data)
        file["digest"] = "sha256:" + "b" * 64
        two = assets.release(spec, data)
        self.assertNotEqual(one["sha"], two["sha"])
        self.assertEqual(one["url"], two["url"])

    def test_restrictions(self):
        for name in ["only", "ignore", "sources"]:
            with self.subTest(name=name):
                self.setUp()
                self.row[name] = {
                    "only": "Mod asset|Different|",
                    "ignore": ["Mod asset|Test|"],
                    "sources": [],
                }[name]
                token = self.sync()["token"]
                with patch.object(acquisition, "github") as request:
                    self.assertEqual(p.catalog(token)["offers"], [])
                    request.assert_not_called()

    def test_stale(self):
        token = self.sync()["token"]
        self.row["sources"] = []
        self.assertTrue(self.sync()["conflict"])
        self.assertFalse(self.sync(token)["conflict"])
        with self.assertRaises(ValueError):
            p.catalog(token)

    def test_legacy_and_fetch(self):
        out = io.BytesIO()
        p.handle("profiles2", out)
        self.assertEqual(json.loads(out.getvalue())["schema"], 2)
        for cmd in ["fetch", "profiles2 extra", "sync2 bad", "shell", "catalog"]:
            with self.assertRaises(ValueError):
                p.handle(cmd, io.BytesIO())
        token = self.sync()["token"]
        content = b"only these bytes"
        sha = hashlib.sha256(content).hexdigest()
        f = CACHE / (sha + ".apk")
        f.write_bytes(content)
        o = dict(
            pkg=pkg, size=len(content), source="Mod asset", label="Test", link="", at=p.time.time()
        )
        save(p.INDEX, dict(token=token, files={sha: o}))
        out = io.BytesIO()
        cmd = f"fetch2 {token} {sha}"
        p.handle(cmd, out)
        self.assertEqual(out.getvalue(), content)
        f.write_bytes(b"x" * len(content))
        with self.assertRaises(ValueError):
            p.handle(cmd, io.BytesIO())

        self.assertFalse(f.exists())
        self.assertTrue(any(CACHE.glob(sha+".*.invalid")))

    def test_flood(self):
        path = root / "budget.json"
        state = channels.reserve(path, 100)
        channels.finish(path, state, dict(error="cooldown", seconds=9999), 150)
        with self.assertRaises(ValueError):
            channels.reserve(path, 10149)
        self.assertGreater(read(path)["until"], 10149)

    def test_suspend(self):
        path = root / "budget.json"
        channels.finish(path, channels.reserve(path, 10), {"error": "account warning"}, 100)
        with self.assertRaises(ValueError):
            channels.reserve(path, 900000)

    def test_budget(self):
        for i in range(channels.LIMIT):
            channels.reserve(root / "budget.json", i * 400)
        with self.assertRaises(ValueError):
            channels.reserve(root / "budget.json", 4000)

    def test_incremental(self):
        ch = dict(name="example", id=98765)
        with patch.object(channels, "call", return_value=dict(cursor=6, rows={})) as c:
            channels.releases(ch, {pkg: ["Example"]})
            channels.releases(ch, {pkg: ["Example"]})
            c.assert_called_once()
            with patch("channels.time.time", return_value=10**10):
                channels.releases(ch, {pkg: ["Example"]})
            self.assertEqual(c.call_args.args[0]["cursor"], 6)

    def test_no_unsafe_archive(self):
        f = root / "bad.apk"
        with zipfile.ZipFile(f, "w") as z:
            z.writestr("AndroidManifest.xml", "")
            z.writestr("../data", "x")
        with self.assertRaises(ValueError):
            metadata.read(f)

    def test_rebuild(self):
        def make(name, compressed, data):
            f = root / name
            with zipfile.ZipFile(f, "w", compression=compressed) as z:
                z.writestr("META-INF/services/service", data)
            return fingerprint.fingerprint(f)

        a = make("a", 0, "one")
        b = make("b", 8, "one")
        c = make("c", 8, "two")
        self.assertFalse(fingerprint.compare(a, b)["changed"])
        self.assertEqual(fingerprint.compare(b, c)["changed"], ["other"])

    def test_retry(self):
        with patch.object(acquisition, "github", side_effect=TimeoutError) as request:
            token = self.sync()["token"]
            self.assertIn("TimeoutError", p.catalog(token)["offers"][0]["issue"])
            self.assertIn("TimeoutError", p.catalog(token, pkg)["offers"][0]["issue"])
            self.assertEqual(request.call_count, 1)

    def test_approval_keeps_flood_wait(self):
        path = root / "budget.json"
        channels.finish(
            path, channels.reserve(path, 10), {"error": "account warning", "seconds": 5000}, 100
        )
        channels.approve(path, 110)
        self.assertFalse(read(path)["suspended"])
        with self.assertRaises(ValueError):
            channels.reserve(path, 5099)

    def test_read_only_health_during_check(self):
        with p.lease():
            out = io.BytesIO()
            p.handle("profiles2", out)
            self.assertEqual(json.loads(out.getvalue())["schema"], 2)
            with self.assertRaises(BlockingIOError):
                p.handle("catalog2 " + "1" * 64, io.BytesIO())

    def test_private_numeric_target(self):
        import asyncio, runpy, types

        class Channel:
            pass

        class Flood(Exception):
            seconds = 43200

        fake = types.SimpleNamespace(
            TelegramClient=None,
            types=types.SimpleNamespace(Channel=Channel),
            errors=types.SimpleNamespace(FloodError=Flood),
        )
        with patch.dict(sys.modules, {"telethon": fake}):
            auth = runpy.run_path(str(Path(__file__).parent / "service/broadcast.py"))

        # A custom adapter can evaluate a packaged broadcast in an in-memory module.
        with patch.dict(sys.modules, {"telethon": fake}), patch.object(sys, "path", sys.path.copy()):
            mod = types.ModuleType("broadcast")
            exec(compile((Path(__file__).parent / "service/broadcast.py").read_bytes(),
                         "broadcast", "exec"), vars(mod))
            self.assertEqual(sys.path[0], "/usr/lib/apkupdater")
            self.assertTrue(callable(mod.message_links))

        class Local:
            async def iter_dialogs(self, **kw):
                target = Channel()
                target.id = 93210
                target.broadcast = True
                yield types.SimpleNamespace(is_channel=True, entity=target)

            async def iter_messages(self, *a, **kw):
                if False:
                    yield None

        request = {"channel": "93210", "id": 93210, "terms": {}}
        self.assertEqual(
            asyncio.run(auth["protect"](Local(), request)),
            dict(cursor=0, rows={}, channels={"tg:93210": dict(title="", username="")}),
        )

        class Wait(Local):
            async def iter_dialogs(self, **kw):
                raise Flood()
                yield None

        res = asyncio.run(auth["protect"](Wait(), request))
        self.assertEqual(res["seconds"], 43200)
        self.assertEqual(res["error"], "cooldown")

    def test_empty_and_disabled(self):
        (root / "enabled").unlink()
        try:
            with self.assertRaises(ValueError):
                p.handle("profiles2", io.BytesIO())
        finally:
            (root / "enabled").touch()


if __name__ == "__main__":
    unittest.main()
