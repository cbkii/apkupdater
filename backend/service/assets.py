"""Bounded public GitHub lookups. Construct both destinations, ignore API-supplied download URLs."""

import subprocess as sp, re, json, urllib.parse as u


def segment(x):
    return u.quote_plus(x, safe="").replace("+", "%20").replace("~", "%7E").replace("%2A", "*")


def check(obj):
    if not isinstance(obj, dict) or set(obj) != {"repo", "tag", "file"}:
        raise ValueError("asset")
    repo, tag, name = (obj[k] for k in ("repo", "tag", "file"))
    if not all(isinstance(x, str) for x in (repo, name, tag)):
        raise ValueError("asset")
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,100}/[a-zA-Z0-9_.-]{1,100}", repo) or any(
        p in (".", "..") for p in repo.split("/")
    ):
        raise ValueError("repository")
    if len(tag) > 180 or tag and any(not p.strip() or p in (".", "..") for p in tag.split("/")):
        raise ValueError("tag")
    if (
        not 5 <= len(name) <= 240
        or "/" in name
        or not name.lower().endswith(".apk")
        or any(ord(x) < 32 or x in ("\\", "\x7f") for x in name + tag)
    ):
        raise ValueError("name")
    return (
        "https://github.com/" + repo + "/releases/" + ("tag/" + segment(tag) if tag else "latest")
    )


def release(obj, responses):
    page = check(obj)
    repo, tag, name = (obj[k] for k in ("repo", "tag", "file"))
    endpoint = (
        "https://api.github.com/repos/"
        + repo
        + "/releases/"
        + ("tags/" + segment(tag) if tag else "latest")
    )
    if endpoint not in responses:
        responses[endpoint] = json.loads(
            sp.check_output(
                [
                    "/usr/bin/curl",
                    "-q",
                    "--proto",
                    "=https",
                    "--max-time",
                    "14",
                    "-fsS",
                    "--max-filesize",
                    "8000000",
                    endpoint,
                ],
                stderr=sp.DEVNULL,
                timeout=17,
            )
        )
    data = responses[endpoint]
    actual = data["tag_name"]
    if data["draft"] or not actual or tag and actual != tag:
        raise ValueError("release")
    check(dict(obj, tag=actual))
    (a,) = [a for a in data["assets"] if a["state"] == "uploaded" and a["name"] == name]
    sha = (a.get("digest") or "").removeprefix("sha256:")
    if sha and not re.fullmatch("[0-9a-f]{64}", sha) or not 0 < a["size"] <= 629145600:
        raise ValueError("asset metadata")
    url = (
        "https://github.com/" + repo + "/releases/download/" + segment(actual) + "/" + segment(name)
    )
    return dict(
        pkg="asset-" + str(int(a["id"])),
        size=a["size"],
        name=name,
        sha=sha,
        url=url,
        page=page,
        edition=repo,
        stamp=a["updated_at"],
    )
