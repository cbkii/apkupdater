import sys, json, hashlib, subprocess as sp, re, time, os, urllib.parse as url
from pathlib import Path
from targets import asset
from common import CONFIG


def release(pkg, projects):
    repo, pattern = projects[pkg]
    if repo == "F-Droid":
        d = json.loads(
            sp.check_output(
                [
                    "curl",
                    "-q",
                    "--proto",
                    "=https",
                    "--max-time",
                    "16",
                    "-fsS",
                    "--max-filesize",
                    "850000",
                    "https://f-droid.org/api/v1/packages/" + pkg,
                ],
                timeout=20,
            )
        )
        code = int(d["suggestedVersionCode"])
        name = pkg + "_" + str(code) + ".apk"
        release = next(i for i in d["packages"] if i["versionCode"] == code)
        return dict(
            pkg=pkg,
            version=release["versionName"],
            sha="",
            size=580000000,
            name=name,
            url="https://f-droid.org/repo/" + name,
            page="https://f-droid.org/packages/" + pkg + "/",
            stamp="",
            edition=repo,
        )
    u = "https://api.github.com/repos/" + repo + "/releases/latest"
    d = json.loads(
        sp.check_output(
            [
                "curl",
                "-q",
                "--proto",
                "=https",
                "--max-time",
                "16",
                "-fsS",
                "--max-filesize",
                "8500000",
                u,
            ],
            stderr=sp.DEVNULL,
            timeout=19,
        )
    )
    assert not d["draft"] and not d["prerelease"]
    a = asset([a for a in d["assets"] if a["state"] == "uploaded" and re.fullmatch(pattern, a["name"])],CONFIG)
    sha = (a["digest"] or "").removeprefix("sha256:")
    assert (not sha or re.fullmatch("[a-f0-9]{64}", sha)) and 100000 < a["size"] < 629145600
    tag = d["tag_name"]
    assert re.fullmatch("[a-zA-Z0-9._-]+", tag)
    root = "https://github.com/" + repo + "/releases/"
    assert url.unquote(a["browser_download_url"]) == root + "download/" + tag + "/" + a["name"]
    return dict(
        pkg=pkg,
        version=tag,
        sha=sha,
        size=a["size"],
        name=a["name"],
        url=a["browser_download_url"],
        page=root + "tag/" + tag,
        stamp=a["updated_at"],
        edition=repo,
    )
