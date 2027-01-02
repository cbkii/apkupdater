import sys, json, hashlib, subprocess as sp, re, time, os, urllib.parse as url
from pathlib import Path
from targets import asset
from common import CONFIG


def release(pkg, projects, session=None, row=None):
    import releases
    rules=(row or {}).get("releaseRule")
    info={}
    repo, pattern = projects[pkg]
    if repo == "F-Droid":
        import listings
        d=json.loads(listings.get("https://f-droid.org/api/v1/packages/"+pkg,850000,16))
        code = int(d["suggestedVersionCode"])
        if rules:
            info,code=releases.select(row, [[(dict(version=v["versionName"],code=v["versionCode"],
                file=pkg+"_"+str(v["versionCode"])+".apk",latest=v["versionCode"]==code),v["versionCode"],(0,0))]
                for v in d["packages"]])
        name = pkg + "_" + str(code) + ".apk"
        release = next(i for i in d["packages"] if i["versionCode"] == code)
        return dict(
            pkg=pkg,
            version=release["versionName"], **({"releaseInfo":info} if info else {}),
            sha="",
            size=580000000,
            name=name,
            url="https://f-droid.org/repo/" + name,
            page="https://f-droid.org/packages/" + pkg + "/",
            stamp="",
            edition=repo,
        )
    u = "https://api.github.com/repos/" + repo + "/releases/latest"
    import listings
    def matching(files):
        return [a for a in files if a["state"]=="uploaded" and re.fullmatch(pattern,a["name"])]
    if rules:
        info,d,a=releases.github(row,repo,session if session is not None else {},matching)
    else:
        d=listings.release(u,session if session is not None else {})
        assert not d["draft"] and not d["prerelease"]
        a=asset(matching(d["assets"]),CONFIG)
    sha = (a["digest"] or "").removeprefix("sha256:")
    assert (not sha or re.fullmatch("[a-f0-9]{64}", sha)) and 100000 < a["size"] < 629145600
    tag = d["tag_name"]
    assert re.fullmatch("[a-zA-Z0-9._-]+", tag)
    root = "https://github.com/" + repo + "/releases/"
    assert url.unquote(a["browser_download_url"]) == root + "download/" + tag + "/" + a["name"]
    return dict(
        pkg=pkg,
        version=tag, **({"releaseInfo":info} if info else {}),
        sha=sha,
        size=a["size"],
        name=a["name"],
        url=a["browser_download_url"],
        page=root + "tag/" + tag,
        stamp=a["updated_at"],
        edition=repo,
    )
