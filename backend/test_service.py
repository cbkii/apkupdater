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
        self.assertEqual(asyncio.run(auth["protect"](Local(), request)), dict(cursor=0, rows={}))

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
