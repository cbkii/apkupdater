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
    def test_channel_recommendations_are_passive_and_pilot_is_scoped(self):
        d=p.discovery
        channel=dict(id=12345,name="newsfeed",source="Telegram")
        with patch.dict(p.CONFIG,channels=[channel]),patch.object(channels,"call",side_effect=AssertionError):
            save(d.SEEDS,{"67890":dict(name="New source",targets=[pkg])})
            row=dict(self.row,individual=True,sources=["tg:12345"])
            save(p.POLICY,dict(items={pkg:row}))
            hit=dict(pkg=pkg,origin="tg:67890",originalMid=222,published=int(p.time.time()),doc=1)
            d.record([hit,hit,dict(hit,originalMid=0),dict(hit,origin="tg:54321",doc=0)])
            def run(cmd):
                buf=io.BytesIO()
                p.handle(cmd,buf)
                return json.loads(buf.getvalue())
            s=run("manage2")
            self.assertEqual(len(s["channels"]),1)
            self.assertEqual([v["hits"] for v in s["suggestions"]],[1,1])
            self.assertEqual(s["suggestions"][0]["gaps"],[pkg])
            self.assertFalse(s["suggestions"][1]["reviewed"])
            cmd="pilot2 "+s["revision"]+" "
            with self.assertRaises(ValueError):run(cmd+"54321 "+pkg)
            with self.assertRaises(ValueError):run(cmd+"67890 unknown.app")
            live=run(cmd+"67890 "+pkg)
            self.assertEqual(live["channels"][-1]["pilotPkg"],pkg)
            self.assertEqual(run(cmd+"0 stop")["ack"],"conflict")
            with self.assertRaises(ValueError):run("pilot2 "+live["revision"]+" 67890 "+pkg)
            self.assertEqual(run("pilot2 "+live["revision"]+" 0 stop")["pilot"],{})
            self.assertFalse(p.permitted(dict(row,sources=["tg:67890"]),"tg:67890","Broadcast"))
            self.assertFalse((root/"telegram-budget.json").exists())


    def test_restricted_management(self):
        import base64
        def send(command):
            stream=io.BytesIO()
            p.handle(command,stream)
            return json.loads(stream.getvalue())
        first=send("manage2")
        self.assertNotIn("config",first)
        self.assertEqual(first["profiles"][0]["terms"],["Example"])
        cmd="tune2 "+first["revision"]
        for v in (" 9 2000 12 1"," 2 1024 12 1"," 3 1536 200 1"," 2 2048 10 0"," 2 2000 12 3 ping"):
            with self.assertRaises(ValueError):send(cmd+v)
        s=send(cmd+" 2 2000 12 3")
        self.assertEqual(s["limits"]["browserAttempts"],2)
        self.assertEqual(send(cmd+" 1 3000 12 3")["ack"],"conflict")
        self.assertEqual(p.limits()["reserveMiB"],2000)
        with patch.dict(p.CONFIG,limits={"browserAttempts":1,"reserveMiB":3000}):
            self.assertEqual(p.limits()["reserveMiB"],3000)
            self.assertEqual(p.limits()["browserAttempts"],1)
        s=send("tune2 "+s["revision"]+" 3 1536 32 7")
        self.assertEqual(s["limits"],first["limits"])
        def edit(k,v):
            data=base64.urlsafe_b64encode(json.dumps(dict(pkg=k,add=v)).encode()).decode().rstrip("=")
            return send("alias2 "+s["revision"]+" "+data)
        for k,v in (("org.unknown",["example"]), (pkg,[".*test"]), (pkg,["https://example.org"])):
            with self.assertRaises(ValueError):edit(k,v)
        s=edit(pkg,["Example","Foo Pro","foo pro"])
        self.assertEqual(s["profiles"][0]["extra"],["Foo Pro"])
        self.assertEqual(p.management.profiles()[pkg],["Example","Foo Pro"])
        self.assertEqual(p.CONFIG["apps"][pkg]["terms"],["Example"])
        self.assertEqual(edit(pkg,[])["profiles"][0]["extra"],[])
        self.assertFalse((root/"telegram-budget.json").exists())

    def test_panel_evidence(self):
        import rock,listings
        profile=dict(rock="demo",terms=["Demo"],pkg=pkg,variant="Mod 2")
        link="https://www.rockmods.net/apps/demo-mod-apk"
        listing=('<script type="application/ld+json">'+json.dumps({"@type":"SoftwareApplication",
                 "name":"Demo (Premium)","url":link,"softwareVersion":"3.0","operatingSystem":"Android"})+
                 '</script><a href="https://play.google.com/store/apps/details?id='+pkg+'"></a>'
                 '<a href="/download/demo-mod-apk?version=3.0">Download</a>'
                 '<h2>MOD Features</h2><p>Mod 1</p><li>Mod by First</li>'
                 '<p>MOD <!-- -->2</p><li>Feature listed</li><li>Mod by Second</li>').encode()
        panel=(b'<h1>Demo (Premium)</h1><p>v3.0 - files</p>'
               b'<span>Download Mod 1</span><span>99 MB</span><a href="/file/abc">Link 1</a>'
               b'<span>Download Mod 2</span><span>Arm64</span><span>12.5 MB</span><a href="/file/cba">Link 1</a>')
        with patch.object(listings,"get",side_effect=[listing,panel]) as fetch:
            item=acquisition.listing(profile)
            item["abis"]=["arm64-v8a"]
            job={}
            info=acquisition.describe(item,job,20)
            self.assertEqual(info["size"],"12.5 MB")
            self.assertEqual(info["edition"],"Premium")
            self.assertEqual(info["credit"],"Second")
            self.assertEqual(info["claims"],["Feature listed"])
            self.assertEqual(info,acquisition.describe(item,job,20))
            self.assertEqual(fetch.call_count,2)
            self.assertNotIn("size",rock.download_info(item,panel.replace(b"v3",b"v4")))
            self.assertNotIn("size",rock.download_info(item,panel.replace(b"Arm64",b"x86")))
            self.assertIsNone(acquisition.describe(dict(item,packageListed=False),job,20))


    def test_queued_rock_rotates_without_preempting_primary_or_moving_fallback(self):
        tasks=[(0,"a","a","","","rock",{}, ""), (1,"b","b","","","rock",{},""),
               (0,"c","b","","","telegram",{}, ""), (0,"d","b","","","telegram",dict(fallbackFor="RockMods"),"")]
        jobs={"b":{"queuedAt":12}}
        self.assertEqual([r[1] for r in p.work_order(tasks,jobs,14)],["c","b","a","d"])
        jobs["b"]["next"]=40
        self.assertEqual(list(p.work_order(tasks,jobs,14))[-2][1],"b")

    def test_wait_budget_scoped_to_release(self):
        ref="https://www.rockmods.net/apps/test#2.3"
        p.routes.record(ref,"rock:0","zdrive.to","timeout")
        self.assertTrue(p.routes.needs_full_window(ref,[3,0],130))
        self.assertFalse(p.routes.needs_full_window(ref,[3,0],240))
        self.assertFalse(p.routes.needs_full_window(ref+"1",[0],130))
        self.assertFalse(p.routes.needs_full_window(ref,[1],130))

    def test_mirror_times_and_paths(self):
        import browser
        self.assertEqual(browser.wait_seconds("Ready in 00:00"),0)
        self.assertEqual(browser.wait_seconds("Download available in 00:12"),12)
        self.assertEqual(browser.wait_seconds("Wait 5 seconds • Generating link in 1:03"),63)
        self.assertEqual(browser.wait_seconds("219 MB • download now"),0)
        base="https://www.rockmods.net/download/app-mod-apk/?version=5"
        self.assertTrue(browser.page_link("app","5",base))
        self.assertFalse(browser.page_link("app","5",base+"&version=6"))
        self.assertFalse(browser.page_link("app","5",base+"&tier=vip"))
        self.assertFalse(browser.page_link("app","5",base.replace("app-mod","other-mod")))

    def test_completed_download_reuses_inode_and_refuses_symlinks(self):
        import browser
        with tempfile.TemporaryDirectory() as tmp:
            directory=Path(tmp)
            src=directory/"temporary"
            src.write_bytes(b"PK\x03\x04"+bytes(65536))
            inode=src.stat().st_ino
            h=browser.publish(src,directory)
            cached=directory/(h+".apk")
            self.assertEqual(inode,cached.stat().st_ino)
            src.write_bytes(cached.read_bytes())
            self.assertEqual(browser.publish(src,directory),h)
            self.assertEqual(inode,cached.stat().st_ino)
            cached.unlink()
            cached.symlink_to(src)
            self.assertEqual(browser.publish(src,directory),"unexpected cache entry")
            self.assertTrue(src.exists())

    def test_retry_never_repeats_top_slot_while_other_routes_remain(self):
        with patch.object(p.routes,"stats",return_value={"rock:2":{"n":20,"ok":20}}):
            self.assertEqual(p.routes.slots(0,[2],3),[0,1])
            self.assertEqual(p.routes.slots(3,[0,1,2],3)[0],2)
            self.assertEqual(p.routes.slots(4,[],1),[0])

    def test_targeted_channel_does_not_destroy_other_cached_hits(self):
        name=dict(name="release1",id=32456)
        path=root/"feed-32456.json"
        terms={"a":["one"],"b":["two"]}
        hits={key:dict(edited=int(p.time.time()),mid=10) for key in terms}
        save(path,dict(rows=hits,terms=terms,linkSchema=2,cursor=11))
        with patch.object(channels,"call",return_value=dict(rows={},cursor=12)) as call:
            self.assertEqual(list(channels.releases(name,{"a":["one"]})),["a"])
            self.assertEqual(channels.releases(name,terms),hits)
            self.assertFalse(channels.releases(name,{"b":["new"]},False))
            self.assertEqual(call.call_count,1)
            self.assertEqual(call.call_args.args[0]["cursor"],0)
            save(path,dict(read(path),at=0))
            channels.releases(name,terms)
            self.assertEqual(call.call_args.args[0]["cursor"],0)

    def test_compact_and_legacy_protocol(self):
        import gzip
        self.row.update(sources=[])
        token=self.sync()["token"]
        def response(command):
            stream=io.BytesIO()
            p.handle(command,stream)
            return stream.getvalue()
        with patch.dict(p.CONFIG,homeLan="192.168.20.3",homeClient="192.168.20.9"):
            brief=json.loads(response("profiles3"))
            self.assertTrue(brief["compact"] and brief["syncCurrent"])
            self.assertEqual(brief["homeLan"],"192.168.20.3")
            self.assertNotIn("annotations",brief)
            self.assertIn("annotations",json.loads(response("profiles2")))
            self.assertEqual(json.loads(response("catalog2 "+token)),
                             json.loads(gzip.decompress(response("catalog3 "+token))))
            save(p.POLICY,dict(read(p.POLICY),at=0))
            self.assertFalse(p.brief()["syncCurrent"])
            with self.assertRaises(ValueError): response("catalog3 "+"0"*64)

    def test_recover_completed_check_without_reacquiring(self):
        import gzip
        self.row.update(sources=[])
        token=self.sync()["token"]
        request="f"*32
        def call(cmd):
            out=io.BytesIO()
            p.handle(cmd,out)
            return json.loads(gzip.decompress(out.getvalue()))
        response=call(f"catalog4 {token} {request}")
        recover=f"recover4 {token} {request}"
        with patch.object(p,"catalog",side_effect=AssertionError("reissued acquisition")):
            self.assertEqual(dict(response,recovered=True),call(recover))
            with self.assertRaises(ValueError): call(recover[:-1]+"a")
            with self.assertRaises(ValueError): call("recover4 "+"0"*64+" "+request)
            with patch.object(p.time,"time",return_value=p.time.time()+310):
                with self.assertRaises(ValueError): call(recover)
            with patch.dict(p.CONFIG,limits=dict(browserAttempts=2)):
                with self.assertRaises(ValueError): call(recover)
            save(root/"results.json",dict(changed={}))
            with self.assertRaises(ValueError): call(recover)
        self.assertIn("durationMs",p.brief()["lastCheck"])

    def test_conditional_and_shared_release_listing(self):
        import listings
        endpoint="https://api.github.com/repos/example/example/releases/latest"
        def first(argv,**kw):
            Path(argv[argv.index("--etag-save")+1]).write_bytes(b'W/"first"\n')
            return b'{"tag":"one"}200'
        with tempfile.TemporaryDirectory() as d,patch.object(listings,"DIR",Path(d)),patch.object(
                listings.sp,"check_output",side_effect=first) as request:
            session={}
            for i in range(12):
                self.assertEqual(listings.release(endpoint,session)["tag"],"one")
            self.assertEqual(request.call_count,1)
            request.side_effect=None
            request.return_value=b"304"
            self.assertEqual(listings.release(endpoint,{})["tag"],"one")
            self.assertIn('If-None-Match: W/"first"',request.call_args.args[0])
            path=next(Path(d).glob("*.etag"))
            path.write_bytes(path.read_bytes()[:-5])
            request.return_value=b'{"tag":"two"}200'
            self.assertEqual(listings.release(endpoint,{})["tag"],"two")
            self.assertNotIn("-H",request.call_args.args[0])
            request.return_value=b'503'
            session={}
            for i in range(3):
                with self.assertRaises(ValueError):listings.release(endpoint,session)
            self.assertEqual(request.call_count,4)

    def test_cache_mutation_forces_digest_check(self):
        h=hashlib.sha256(b"data").hexdigest()
        with tempfile.TemporaryDirectory() as d,patch.object(acquisition,"sha256",wraps=acquisition.sha256) as check:
            f=Path(d)/(h+".apk")
            f.write_bytes(b"data")
            st=f.stat()
            meta=f.with_suffix(".sdk"+str(p.CONFIG.get("sdk",35))+".json")
            save(meta,dict(schema=4,stamp=[4,st.st_mtime_ns,st.st_ctime_ns],fp=dict(sha=h,markers=[],versions=[]),
                           meta=dict(size=4,names={},pkg=pkg,code=1,version="1",minimum=22,
                                     abi=[],embedded=[],schemes=["v2"],manifest="test",cert="a"*64)))
            a=dict(sha=h,stamp="date",url="https://example.org/a.apk",size=4)
            self.assertEqual(acquisition.fetch(a,Path(d)),h)
            check.assert_not_called()
            f.write_bytes(b"oops")
            os.utime(f,ns=(st.st_atime_ns,st.st_mtime_ns))
            with patch.object(acquisition.sp,"run",return_value=acquisition.sp.CompletedProcess([],1)):
                with self.assertRaises(ValueError):acquisition.fetch(a,Path(d))
            check.assert_called_once()
            self.assertFalse(f.exists())

    def test_tidy_only_expired_disposable_entries(self):
        import listings
        with tempfile.TemporaryDirectory() as d,patch.object(listings,"DIR",Path(d)),patch.object(listings,"CACHE",Path(d)):
            h="a"*64
            for suffix in [".etag",".part",".apk",".json",".invalid"]:
                f=Path(d)/(h+suffix)
                f.write_bytes(b"1")
                os.utime(f,(10,10))
            (Path(d)/("b"*64+".part")).write_bytes(b"1")
            self.assertEqual(listings.tidy(p.limits()),2)
            self.assertEqual(len(list(Path(d).iterdir())),4)
            with patch.dict(p.CONFIG,limits={"browserAttempts":0}):
                with self.assertRaises(ValueError):p.limits()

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

    def test_classify_before_selecting(self):
        import variants
        candidate = dict(pkg=pkg, source="Mod asset", edition="Publisher", code=9000,
                         version="591.2.0.61.56", cert="c"*64, sha="d"*64,
                         verification="signature verified")
        identity=variants.identity(candidate)
        rule=dict(self.row,code=8000,signer=candidate["cert"], installedName="591.1.0.61.56",
                  installedVariant=identity, variantOnly="",variantPrefer=identity,
                  installedSha="a"*64, variantExclude=[])
        def status(**changes):
            return variants.classify(rule, dict(candidate, **changes),p.TEST)
        self.assertEqual(status(), "Upgrade")
        self.assertEqual(status(sha=rule["installedSha"]), "Installed")
        self.assertEqual(status(version="583.0.0.39.55",code=2100000000), "Downgrade")
        self.assertEqual(status(code=7999), "Downgrade")
        self.assertEqual(status(version="591.1.0.61.56"), "Rebuild")
        self.assertEqual(status(code=8000), "Rebuild")
        self.assertEqual(status(version="591.2.0-beta"), "Alternative")
        self.assertEqual(status(cert="a"*64), "Alternative")
        self.assertEqual(status(edition="Another edition"), "Alternative")
        self.assertEqual(status(channel={"build":"9001"}), "Alternative")
        self.assertEqual(status(channel={"advertisedVersion":"550.0"}), "Alternative")
        self.assertEqual(status(source="RockMods"), "Upgrade")
        rule.update(variantPrefer="b"*64)
        self.assertEqual(status(), "Alternative")
        self.assertEqual(status(edition="Another edition"), "Alternative")

    def test_variant_policy_sync_rechecks_cached_grants(self):
        import variants
        key=variants.identity(dict(pkg=pkg,edition="Test"))
        self.row.update(installedName="1.8",installedVariant=key,installedSha="a"*64,
                        variantOnly=key,variantPrefer=key,variantExclude=[])
        token=self.sync()["token"]
        obj=dict(at=int(p.time.time()),pkg=pkg,source="Mod asset",label="Test",link="",variant=key)
        save(p.INDEX,dict(token=token,files={"f"*64:obj}))
        self.row.update(variantExclude=[key],variantOnly="",variantPrefer="")
        new=self.sync(token)["token"]
        self.assertNotEqual(new,token)
        self.assertEqual(read(p.INDEX)["files"],{})
        self.assertEqual(self.sync(new)["token"], new)
        self.row.update(variantExclude=[])
        self.assertTrue(self.sync(token)["conflict"])
        self.assertEqual(read(p.POLICY)["items"][pkg]["variantExclude"],[key])
        self.row.update(installedSha="not a checksum")
        with self.assertRaises(ValueError): self.sync(new)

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

    def test_browser_budget_rotates_queued_work(self):
        data={name:dict(rock="example") for name in [pkg,"org.example.Other","org.example.Third"]}
        listing=dict(link="https://www.rockmods.net/apps/test",version="5",issue="")
        self.row.update(sources=["RockMods"])
        with patch.dict(p.CONFIG,apps=data,limits={"browserAttempts":1}), patch.object(
                p,"packages",list(data)), patch.object(acquisition,"listing",return_value=listing) as check, patch.object(
                acquisition,"browser",return_value="owner verification on mirror") as browser:
            token=p.accept(dict(schema=2,items={name:self.row for name in data},base=""))["token"]
            p.catalog(token)
            self.assertEqual(browser.call_count,1)
            self.assertEqual(check.call_count,3)
            p.catalog(token)
            self.assertEqual(browser.call_count,2)
            self.assertEqual(check.call_count,4)
            self.assertEqual(read(root/"last-check.json")["browser"],1)
            p.catalog(token)
            self.assertEqual(browser.call_count,3)

    def test_listing_retained_during_challenge_backoff(self):
        self.row.update(sources=["RockMods"])
        listing=dict(link="https://www.rockmods.net/apps/test",version="6.110.2",issue="",packageListed=True,revision="current",routeCount=1)
        with patch.dict(p.CONFIG,apps={pkg:dict(rock="test")}), patch.object(
                acquisition,"listing",return_value=listing) as readListing, patch.object(
                acquisition,"browser",return_value="owner verification on mirror") as browser:
            token=self.sync()["token"]
            p.catalog(token,pkg)
            row=p.catalog(token)["offers"][0]
            self.assertEqual((row["version"],row["stage"],row["sha"]),("6.110.2","pending",""))
            readListing.assert_called_once()
            old=read(root/"results.json")
            next(iter(old.values()))["version"]=""
            save(root/"results.json",old)
            self.assertEqual(p.catalog(token,pkg)["offers"][0]["version"],"6.110.2")
            browser.assert_called_once()

    def test_manual_rock_alternative_separate_from_updates(self):
        profile=dict(rock="example",terms=["Example"],requireEdition=True,edition="Original")
        self.row.update(sources=["RockMods"])
        listing=dict(link="https://www.rockmods.net/apps/example",version="5.8",issue="Different edition",packageListed=True)
        with patch.dict(p.CONFIG,apps={pkg:profile}), patch.object(acquisition,"listing",return_value=listing), patch.object(
                acquisition,"browser",return_value="owner verification on mirror") as browser:
            token=self.sync()["token"]
            self.assertEqual(p.catalog(token,pkg)["offers"][0]["stage"],"alternative")
            browser.assert_not_called()
            listing["routeCount"]=1
            result=p.catalog(token,pkg,rock_only=True)["offers"][0]
            self.assertIn("owner verification",result["issue"])
            self.assertTrue(browser.called)
            count=browser.call_count
            p.catalog(token,pkg,rock_only=True)
            self.assertEqual(browser.call_count,count)
            self.row.update(sources=[])
            changed=self.sync(token)["token"]
            with self.assertRaises(ValueError):p.catalog(changed,pkg,rock_only=True)
            with self.assertRaises(ValueError):p.catalog(token,pkg,rock_only=True)

    def test_manual_rock_no_wrong_package_or_telegram(self):
        self.row.update(sources=["RockMods","Telegram"])
        listing=dict(link="https://www.rockmods.net/apps/example",version="5.8",issue="Different edition",packageListed=False)
        with patch.dict(p.CONFIG,apps={pkg:dict(rock="example")}), patch.object(acquisition,"listing",return_value=listing), patch.object(
                acquisition,"browser") as browser, patch.object(channels,"releases") as read_feed:
            p.catalog(self.sync()["token"],pkg,rock_only=True)
            browser.assert_not_called()
            read_feed.assert_not_called()

    def test_per_stage_public_wait(self):
        import browser
        self.assertGreater(browser.idle_limit("zdrive.to",True),60)
        self.assertEqual(browser.idle_limit("zdrive.to",False),30)
        self.assertEqual(browser.idle_limit("notzdrive.to",True),30)

    def test_mirror_metadata_before_verification(self):
        import rock, listings
        page="https://devuploads.com/demofile12"
        html='<div>Ad 10 MB</div><p class="file-card-meta">284.1 MB</p><p class="dl-url"><strong>Demo.apk</strong> (284.1 MB)</p>'
        self.assertEqual(rock.mirror_details(page,html)["size"],"284.1 MB")
        self.assertNotIn("size",rock.mirror_details(page,html.replace("284.1","34",1)))
        self.assertNotIn("size",rock.mirror_details(page,"<p>100 MB</p>"))
        for bad in (page+"?token=123",page.replace(".com",".com.invalid"),page+"/VIP"):
            self.assertFalse(rock.mirror_details(bad,html))
        panel=(b'<h1>Demo</h1><p>v3.0 - Downloads</p><a href="/file/example">'
               b'<span>Download Mod2</span><span>Armv7 + Arm64</span></a>')
        item=dict(version="3.0",headline="Demo",downloadPage="https://www.rockmods.net/download/demo",
                  packageListed=True,abis=["arm64-v8a"])
        with patch.object(listings,"get",return_value=panel),patch.object(acquisition.sp,"check_output",
                side_effect=[page.encode(),html.encode()+b"200",page.encode()]) as fetch:
            self.assertEqual(acquisition.retry_panel(item,{},40),1)
            info=item["panel"]
            self.assertEqual((info["variant"],info["size"],info["mirror"]),("Mod 2","284.1 MB",page))
            self.assertNotIn("/file/",json.dumps(info))
            self.assertEqual(acquisition.retry_panel(item,info,40),1)
            self.assertEqual(fetch.call_count,3)
            self.assertEqual(acquisition.retry_panel(dict(item,version="4"),{},40),0)
            self.assertEqual(acquisition.retry_panel(dict(item,packageListed=False),{},40),0)
            self.assertEqual(fetch.call_count,3)

    def test_publisher_version_space_and_other_package(self):
        import rock, browser, listings
        for q in ("version=2.0.6","version=2.0.6%20"):
            self.assertTrue(browser.page_link("demo","2.0.6","https://www.rockmods.net/download/demo-mod-apk?"+q))
        for q in ("version=2.0.60","version=2.0.6&next=1","version=2.0.6&version=2.0.6"):
            self.assertFalse(rock.version_query(q,"2.0.6"))
        item=dict(packageListed=False,issue="Different package",version="2.0.6",headline="Demo+",
                  revision="abc",sdk=35,abis=[],variant="",customVariant=False,abiPattern="",details={},sections={},
                  downloadPage="https://www.rockmods.net/download/demo-mod-apk?version=2.0.6%20")
        panel=(b'<h1>Demo+</h1><p>v2.0.6 - Downloads</p><a href="/file/example">'
               b'<span>Download</span><span>UNIVERSAL</span><span>46.0 MB</span></a>')
        with patch.object(listings,"get",return_value=panel),patch.object(acquisition,"public_file_card",side_effect=AssertionError):
            self.assertEqual(acquisition.describe(item,{},35)["size"],"46.0 MB")
            self.assertEqual(acquisition.retry_panel(item,{},35),0)

    def test_rock_retry_during_site_wait(self):
        self.row.update(sources=["RockMods"])
        entry=dict(link="https://www.rockmods.net/apps/demo",version="6.1",issue="",packageListed=True,
                   revision="one",routeCount=1,headline="Demo",sdk=35,abis=[],variant="",customVariant=False,
                   abiPattern="",details={},sections={})
        def panel(it,old,seconds):
            it["panel"]={"size":"284.1 MB","version":"6.1"}
            return 1
        with patch.dict(p.CONFIG,apps={pkg:dict(rock="demo")}),patch.object(
                acquisition,"listing",side_effect=lambda _:dict(entry)) as listing,patch.object(
                acquisition,"retry_panel",side_effect=panel),patch.object(channels,"releases",side_effect=AssertionError),patch.object(
                acquisition,"browser",return_value="owner verification on devuploads.com") as browser:
            token=self.sync()["token"]
            first=p.catalog(token,pkg,rock_only=True)["offers"][0]
            self.assertGreater(first["retryAfter"],p.time.time())
            for _ in range(2):
                r=p.catalog(token,pkg,rock_only=True)["offers"][0]
                self.assertEqual(r["listing"]["size"],"284.1 MB")
                self.assertEqual(r["retryAfter"],first["retryAfter"])
                self.assertFalse(r["sha"])
            self.assertEqual(listing.call_count,2)
            browser.assert_called_once()

    def test_rock_retry_new_free_route(self):
        self.row.update(sources=["RockMods"])
        entry=dict(link="https://www.rockmods.net/apps/demo",version="6.1",issue="",packageListed=True,
                   revision="one",routeCount=1)
        with patch.dict(p.CONFIG,apps={pkg:dict(rock="demo")}),patch.object(
                acquisition,"listing",side_effect=lambda _:dict(entry)),patch.object(
                acquisition,"retry_panel",return_value=2),patch.object(
                acquisition,"browser",side_effect=["owner verification on devuploads.com","a"*64]) as browser,patch.object(
                inspect_apk,"inspect",return_value={"meta":{"pkg":pkg}}),patch.object(
                p,"proof",return_value=dict(p.put(self.row,"RockMods","RockMods",entry["link"],"6.1","cached",sha="a"*64,size=2))):
            token=self.sync()["token"]
            p.catalog(token,pkg,rock_only=True)
            row=p.catalog(token,pkg,rock_only=True)["offers"][0]
            self.assertEqual(row["sha"],"a"*64)
            self.assertEqual([c.args[1] for c in browser.call_args_list],[0,1])
            self.assertNotIn("retryAfter",row)

    def test_post_size_and_architecture(self):
        from free_links import release_fields
        c=dict(id=12345,name="example1",source="Telegram")
        raw=release_fields("Demo Premium 6.109.5 arm7+arm64 (219.8 MB)")
        info=channels.details(c,dict(raw,doc=346,size=124000,mid=35))
        self.assertEqual(info["sizeLabel"],"219.8 MB")
        self.assertEqual(info["attachmentBytes"],124000)
        self.assertEqual(info["architectures"],["arm7","arm64"])
        self.assertEqual(release_fields("Org 3.4.5 42 MB or 72 MB")["sizeLabel"],"")
        self.assertEqual(release_fields("Org 3.4.5 42 MiB")["sizeLabel"],"42 MiB")

    def test_metadata_first_and_scoped_request(self):
        import gzip
        c=dict(id=12345,name="example1",source="Telegram")
        self.row.update(individual=True,sources=["tg:12345","RockMods"],code=14,
                        installedName="2.0.16",installedVariant="",installedSha="",
                        variantOnly="",variantPrefer="",variantExclude=[])
        item=dict(mid=50,edited=123,doc=223,links=[],advertisedVersion="2.0.6",size=389000)
        page=dict(link="https://www.rockmods.net/apps/demo",version="2.0.6",issue="",packageListed=True)
        data={pkg:dict(rock="demo",terms=["Example"])}
        with patch.dict(p.CONFIG,channels=[c],apps=data),patch.object(acquisition,"listing",return_value=page) as listing, \
                patch.object(acquisition,"browser",side_effect=AssertionError),patch.object(channels,"releases",return_value={pkg:item}) as scan, \
                patch.object(channels,"document",side_effect=ValueError("cooldown")) as download:
            token=self.sync()["token"]
            res=p.catalog(token)["offers"]
            self.assertEqual(len(res),2)
            self.assertTrue(all(o["decision"]=="Downgrade" and not o["sha"] for o in res))
            download.assert_not_called()
            key=next(o["channel"]["requestKey"] for o in res if o.get("channel"))
            buf=io.BytesIO()
            p.handle("post4 "+token+" "+"1"*32+" "+pkg+" "+key,buf)
            again=json.loads(gzip.decompress(buf.getvalue()))["offers"]
            self.assertEqual(len(again),2)
            self.assertTrue(any("cooldown" in o["issue"] for o in again))
            self.assertFalse(scan.call_args.args[2])
            listing.assert_called_once()
            download.assert_called_once()
            with self.assertRaises(ValueError):
                p.catalog(token,pkg,post_key="b"*64)
            self.row.update(sources=["RockMods"])
            new=self.sync(token)["token"]
            with self.assertRaises(ValueError):
                p.catalog(new,pkg,post_key=key)
            download.assert_called_once()

    def test_never_resolve_replaced_post_as_original(self):
        c=dict(id=12345,name="example1",source="Telegram")
        self.row.update(individual=True,sources=["tg:12345"],behaviour="manual")
        item=dict(mid=83,edited=321,doc=1234,links=[],advertisedVersion="5.1.8")
        with patch.dict(p.CONFIG,channels=[c]),patch.object(channels,"releases",return_value={pkg:item}), \
                patch.object(channels,"document",side_effect=AssertionError):
            token=self.sync()["token"]
            prior=p.catalog(token)["offers"][0]
            item["edited"]+=1
            res=p.catalog(token,pkg,post_key=prior["channel"]["requestKey"])["offers"][0]
            self.assertIn("Post changed",res["issue"])

    def test_rock_fallback(self):
        channel = dict(id=12345,name="example1",source="RockMods",fallbackFor="RockMods")
        self.row.update(individual=True,sources=["tg:12345","RockMods"])
        listing = dict(link="https://www.rockmods.net/apps/test", version="5",issue="")
        data = {pkg:dict(terms=["Example"],rock="example")}
        with patch.dict(p.CONFIG,channels=[channel],apps=data), \
             patch.object(acquisition,"listing",return_value=listing), \
             patch.object(acquisition,"browser",return_value="a"*64) as browser, \
             patch.object(inspect_apk,"inspect",return_value={"meta":{"pkg":pkg}}), \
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

    def test_rolling_feed_requires_positive_installed_evidence(self):
        o=dict(pkg=pkg,source="RockMods",edition="RockMods",code=5404,version="5.4.4",
               cert="c"*64,sha="a"*64,verification="signature verified",link="https://example.org")
        row=dict(self.row,code=5213,installedName="5.2.13",installedSha="b"*64,signer=o["cert"])
        profile=dict(edition="RockMods",baseline=row["installedSha"])
        def verdict(profile=profile,ledger=None):
            p.identify(o,row,profile,ledger or {})
            return p.variants.classify(row,o,p.TEST)
        self.assertEqual(verdict(),"Upgrade")
        self.assertEqual(verdict(dict(profile,edition="Other")),"Alternative")
        self.assertEqual(verdict(dict(profile,baseline="e"*64)),"Alternative")
        receipt=dict(sha=row["installedSha"],cert=o["cert"],variant=p.variants.identity(o))
        ledger={p.digest([pkg,o["source"],o["edition"],""]):[receipt]}
        self.assertEqual(verdict({},ledger),"Upgrade")
        row.update(variantExclude=[receipt["variant"]])
        self.assertEqual(verdict({},ledger),"Alternative")
        row.update(variantExclude=[],installedVariant="d"*64)
        self.assertEqual(verdict(),"Alternative")

    def test_cached_post_rechecks_history_target_time_and_policy(self):
        import time
        channel=dict(id=12345,name="example1",source="Telegram")
        row=dict(self.row,individual=True,sources=["tg:12345"])
        link="https://example.org/file"
        sha="f"*64
        job=dict(sha=sha,link=link,success=time.time(),target=p.target_id())
        ledger={p.digest([pkg,"tg:12345","Broadcast",""]):[dict(sha=sha,code=8,cert="other")]}
        meta=dict(pkg=pkg,code=8,cert="other")
        def find(**changes):
            return p.cached_post(pkg,"tg:12345","Broadcast",row,channel,dict(job,**changes),{},ledger)
        with patch.dict(p.CONFIG,channels=[channel]), patch.object(p,"locate",return_value=Path(sha+".apk")), patch.object(p.targets,"mismatch",return_value=""), \
             patch.object(p.inspect_apk,"inspect",return_value=dict(meta=meta)), \
             patch.object(p,"proof",return_value=dict(sha=sha,evidence="")) as proof:
            self.assertEqual(find()["sha"],sha)
            self.assertIsNone(find(success=time.time()-8*86400))
            self.assertIsNone(find(target="old"))
            self.assertIsNone(find(termsHash="obsolete"))
            self.assertIsNone(find(sha="d"*64))
            row.update(skip=[sha])
            self.assertIsNone(find())
            row.update(skip=[],sources=[])
            self.assertIsNone(find())
            proof.assert_called_once()

    def test_terms_edits_only_invalidate_changed_packages(self):
        import time
        path=root/"feed-98541.json"
        ch=dict(id=98541,name="sample")
        save(path,dict(at=0,terms={"a":["one"],"b":["two"]},rows={k:dict(edited=time.time()) for k in "ab"}))
        with patch.object(channels,"call",return_value=dict(rows={},cursor=3)):
            self.assertEqual(list(channels.releases(ch,{"a":["one"],"b":["new"]})),["a"])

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


    def test_versioned_leaf_is_not_a_paid_tier(self):
        from free_links import restricted
        self.assertFalse(restricted("https://zdrive.to/d/Example_v1.25_Premium.apk"))
        download = "https://s1.zincdrive.com/d/abc.apk?response-content-disposition=attachment%3B%20filename%3D%22Example_1.69.2_Premium.apk%22"
        self.assertFalse(restricted(download))
        self.assertTrue(restricted(download+"&access=vip"))
        for text in ("https://zdrive.to/vip/Example_1.2_Premium.apk",
                     "https://zdrive.to/free/Example_1.2_Premium_only.apk",
                     "https://zdrive.to/d/Example_1.2_Premium.apk?tier=vip",
                     "https://zdrive.to/d/Example_1.2_Premium.apk?redirect=play.google.com"):
            self.assertTrue(restricted(text))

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

    def test_channel_mirror_resumes_after_budget(self):
        links=["https://uploadrar.com/example1","https://upfilesgo.com/example2"]
        item=dict(edited=2,links=links,freeLinks=1)
        job={}
        with patch.object(p.routes,"mirrors",return_value=links), patch.object(acquisition,"browser",side_effect=["missing file","b"*64]) as fetch, patch.object(inspect_apk,"inspect",return_value={"meta":{"pkg":pkg}}):
            first=p.mirror_file(item,job,"post",p.time.monotonic(),pkg,{"browser":1})
            self.assertIn("Browser queued", first[1])
            self.assertTrue(job.get("queuedAt"))
            self.assertEqual(p.mirror_file(item,job,"post",p.time.monotonic(),pkg,{"browser":1})[0],"b"*64)
            self.assertEqual(fetch.call_args.args[0]["mirror"],links[1])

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

    def test_device_modes(self):
        import targets
        from common import target_id
        arm=["arm64-v8a"]
        self.assertIsNone(targets.rank("v7",arm,36))
        self.assertIsNone(targets.rank("Android 15+ Universal",arm,30))
        self.assertGreater(targets.rank("arm64-v8a",arm,36),targets.rank("universal",arm,36))
        self.assertIsNone(targets.rank("app-x86_64.apk",["x86"],33))
        self.assertEqual(targets.rank("Android 9+ Armv7 + Arm64",arm,36)[1],28)
        data=dict(schema=2,base="",items={pkg:dict(self.row,behaviour="monitor")},device=dict(sdk=33,abi=arm))
        token=p.accept(data)["token"]
        self.assertEqual(target_id(),"33/arm64-v8a")
        with patch.object(acquisition,"github",return_value=("url","today",dict(sha="a"*64,name="file"))), \
             patch.object(acquisition,"fetch") as fetch:
            self.assertEqual(p.catalog(token,pkg)["offers"][0]["stage"],"monitor")
            fetch.assert_not_called()
        data["device"]["abi"]=["x86"]
        data["base"]=token
        self.assertNotEqual(token,p.accept(data)["token"])
        with self.assertRaises(ValueError):p.catalog(token)
        data["device"]["abi"]=[]
        with self.assertRaises(ValueError):p.accept(data)

    def test_only_unpinned_mod_assets_can_roll(self):
        rule = dict(self.row, signer="a"*64, prefer="", only="")
        latest = dict(spec, tag="")
        self.assertTrue(assets.can_roll("Mod asset", latest, rule))
        self.assertFalse(assets.can_roll("Direct asset", latest, rule))
        self.assertFalse(assets.can_roll("Mod asset", spec, rule))
        for key in ("only", "prefer"):
            self.assertFalse(assets.can_roll("Mod asset", latest, dict(rule, **{key:"chosen"})))
        self.assertFalse(assets.can_roll("Mod asset", latest, dict(rule, signer="")))

    def test_rolling_family(self):
        rows=[dict(name=n,state="uploaded") for n in ("kit-2.5-arm64.apk","kit-2.5-x86.apk")]
        self.assertEqual(assets.resolve(rows,"kit-2.4-arm64.apk",True),rows[0])
        with self.assertRaises(ValueError):assets.resolve(rows,"kit-2.4-arm64.apk",False)
        with self.assertRaises(ValueError):assets.resolve(rows+rows,"kit-2.4-arm64.apk",True)

    def test_preparation(self):
        import preload, common
        import variants
        vid=variants.identity(dict(pkg=pkg,edition="Test"))
        self.row.update(behaviour="preload",signer="a"*64,installedName="1.0",installedVariant=vid,
                        installedSha="",variantOnly="",variantPrefer="",variantExclude=[])
        self.sync()
        record=read(p.POLICY)
        now=p.time.time()
        self.assertEqual(len(list(preload.choices(record,now,preload.config()))),1)
        self.assertEqual(list(preload.choices(record,now+90000,preload.config())),[])
        raw=b"fake-verified"
        sha=hashlib.sha256(raw).hexdigest()
        def get(o,folder,limits):
            (folder/(sha+".apk")).write_bytes(raw)
            return sha
        o=dict(url="https://example.org/test",sha=sha,stamp="1",size=len(raw),edition="sample",page="link")
        with patch.object(assets,"release",return_value=o),patch.object(acquisition,"fetch",side_effect=get), \
             patch.object(preload.fingerprint,"fingerprint",return_value={}),patch.object(metadata,"read",return_value=dict(pkg=pkg,code=4,version="2.0",cert=self.row["signer"])):
            self.assertIn("Prepared",preload.run())
            self.assertIn("Recently",preload.run())
            self.assertFalse(preload.claim(dict(o,stamp="2")))
            self.assertEqual(preload.claim(o),sha)
        with common.lease(shared=True):
            with common.lease(shared=True):
                with self.assertRaises(BlockingIOError):
                    with common.lease():pass

    def test_claim_without_published_hash_is_reusable(self):
        import preload
        payload = b"package without published digest"
        sha = hashlib.sha256(payload).hexdigest()
        o = dict(url="https://example.org/rolling", stamp="3", size=len(payload), sha="")
        prepared = root / "prepared"
        prepared.mkdir(mode=0o700, exist_ok=True)
        (prepared / (sha+".apk")).write_bytes(payload)
        save(preload.STATE, dict(files={preload.identity(o):dict(sha=sha, size=len(payload), at=p.time.time())}))
        with patch.object(acquisition.sp, "run") as download:
            self.assertEqual(acquisition.fetch(o), sha)
            self.assertEqual(acquisition.fetch(o), sha)
            download.assert_not_called()
            self.assertNotEqual(acquisition.receipt(o,CACHE), acquisition.receipt(dict(o,stamp="4"),CACHE))

    def test_mirror_scores(self):
        import routes, browser
        u="https://uploadrar.com/public1"
        v="https://upfilesgo.com/public2"
        for _ in range(3):routes.record(u,"tg","cdn.uploadrar.com","verified")
        self.assertEqual(routes.stats()[".com"]["n"],1)
        self.assertEqual(routes.mirrors([v,u]),[u,v])
        routes.record(u,"tg","uploadrar.com","challenge")
        self.assertEqual(routes.mirrors([u,v]),[v])
        self.assertTrue(browser.countdown("Download starts in 01:28"))
        self.assertEqual(browser.obstacle("Disable your ad blocker"),"ad-block prompt")
        self.assertEqual(browser.obstacle("Please complete the CAPTCHA"),"owner verification")
        routes.record("abc","rock:3","uploadrar.com","verified")
        self.assertEqual(routes.slots(0)[0],3)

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



class ReleaseRules(unittest.TestCase):
    def setUp(self):
        folder=tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.tmp=Path(folder.name)
        self.req=dict(enabled=True,tracked=True,pkg="org.example.editor",repo="",hint="demo/editor",
                      hook=False,public=True,installed="a"*64,signer="b"*64,exclude=[])
        state=patch.object(p.upstream,"FILE",self.tmp/"cache.json")
        state.start()
        self.addCleanup(state.stop)

    def test_no_disabled_or_ignored_requests(self):
        with patch("listings.get",side_effect=AssertionError):
            for k in ("enabled","tracked"):
                q=p.upstream.query(dict(self.req,**{k:False}))
                self.assertEqual(q["requests"],0)
            self.assertFalse(p.upstream.FILE.exists())

    def test_exclusion_invalidation_and_exact_evidence(self):
        replies=[b'{"full_name":"demo/editor"}',json.dumps([{"assets":[{
            "state":"uploaded","name":"reader-1.3.apk","digest":"sha256:"+"a"*64}]}]).encode()]
        with patch("listings.get",side_effect=replies) as net:
            result=p.upstream.query(self.req)
            self.assertTrue(result["leads"][0]["verified"])
            self.assertEqual(p.upstream.query(self.req)["requests"],0)
            self.assertFalse(p.upstream.query(dict(self.req,exclude=["demo/editor"]))["leads"])
            self.assertEqual(net.call_count,2)

    def test_renamed_and_archived_are_advisory(self):
        with patch("listings.get",side_effect=[b'{"moved":"https://api.github.com/repositories/12"}',
              b'{"full_name":"new/editor"}',b'{"full_name":"demo/editor","archived":true}']):
            result=p.upstream.query(self.req)
            self.assertEqual(result["leads"][0]["repo"],"new/editor")
            self.assertFalse(result["leads"][0]["verified"])
            self.assertIn("Archived",p.upstream.query(dict(self.req,installed=""))["notice"])

    def test_bounded_backoff_and_untrusted_redirect(self):
        with patch("listings.get",side_effect=[b'{"moved":"https://elsewhere.example/"}',OSError()]) as net:
            for i in range(3):
                row=p.upstream.query(dict(self.req,hint="example/p"+str(i)))
                self.assertIn("deferred",row["notice"])
            self.assertEqual(net.call_count,2)

    def test_cached_negative_never_uses_name_alone(self):
        with patch("listings.get",return_value=b'{"items":[]}') as net:
            req=dict(self.req,hint="")
            self.assertFalse(p.upstream.query(req)["leads"])
            self.assertEqual(p.upstream.query(req)["requests"],0)
            self.assertEqual(net.call_count,1)

    def test_shared_rules_are_expanded_before_policy_revision(self):
        f=patch.object(p,"POLICY",self.tmp/"policy")
        row=dict(sources=[],only="",ignore=[],prefer="",skip=[],history=[],code=11,releaseRule=0)
        req=dict(schema=2,items={pkg:row},base="",releaseTable=[dict(p.releases.OPTIONS,days=7)])
        with f,patch.object(p,"INDEX",self.tmp/"index"):
            result=p.accept(req)
            self.assertFalse(result["conflict"])
            self.assertEqual(p.effective_policy()["items"][pkg]["releaseRule"]["days"],7)
            self.assertEqual(p.accept(req)["token"],result["token"])
            with self.assertRaises(ValueError):
                p.accept(dict(req,items={pkg:dict(row,releaseRule=-1)}))

    def test_history_and_lag(self):
        def run(items,old="2.25.1",**options):
            row=dict(installedName=old,code=100,releaseRule=dict(p.releases.OPTIONS,**options))
            return p.releases.select(row,[[ (dict(version=name,code=code),name,1)] for name,code in items])[1]
        rows=[("2.26.12",108),("2.26.9",107),("2.25.18",106)]
        self.assertEqual(run(rows,strategy="Previous minor"),"2.25.18")
        self.assertEqual(run(rows,strategy="Lag",lag=1),"2.26.9")
        self.assertEqual(run([("6.8.3-beta",200),("6.9",201)],"6.8.2-beta"),"6.8.3-beta")
        self.assertEqual(run([("2.1-rc.3",103),("2.1-rc.11",104)],"2.1-rc.2"),"2.1-rc.11")
        for entries in [rows[:1],[("2.30.1",103),("2.28.1",104)]]:
            with self.assertRaises(ValueError):run(entries,strategy="Previous minor")
        for config in [dict(days=5),dict(deferUntil=4000000000)]:
            with self.assertRaises(ValueError):run(rows,**config)

    def test_abi_ambiguity_and_history_fallback(self):
        def asset(name):return dict(name=name,updated_at="2026-01-01T00:00:00Z")
        latest=dict(tag_name="v3.4",assets=[asset("pro-arm64.apk"),asset("lite-arm64.apk")])
        older=dict(tag_name="v3.3",assets=[asset("pro-arm64.apk"),asset("pro-x86.apk")])
        row=dict(installedName="3.1",code=500,releaseRule=dict(p.releases.OPTIONS))
        with patch.dict(p.CONFIG,abi=["arm64-v8a"]),patch("listings.release",return_value=latest),patch(
                "listings.get",return_value=json.dumps([latest,older])):
            def selected():return p.releases.github(row,"demo/reader",{},lambda a:a)
            self.assertEqual(selected()[0]["version"],"v3.3")
            row["releaseRule"]["fallback"]=False
            with self.assertRaises(ValueError):selected()
            row["releaseRule"]["filters"]=[dict(field="Filename",text="pro-",regex=False,exclude=False)]
            self.assertEqual(selected()[0]["version"],"v3.4")
            latest["assets"]=[asset("pro-3.1-arm64.apk")]
            with self.assertRaises(ValueError):selected()


if __name__ == "__main__":
    unittest.main()
