"""Local target profiles. Never infer an installation ABI from the server CPU."""
import re

ALIASES = {
    "arm64-v8a": r"arm64(?:[-_ ]?v8a)?|aarch64|v8a",
    "armeabi-v7a": r"armeabi[-_ ]?v7a?|armv?7a?|v7a?",
    "armeabi": r"armeabi(?![-_ ]?v7)",
    "x86_64": r"x86[_-]64|amd64|x64",
    "x86": r"x86(?![_-]64)",
    "riscv64": r"riscv64",
}
API = {"5":21,"5.1":22,"6":23,"7":24,"7.1":25,"8":26,"8.1":27,"9":28,
       "10":29,"11":30,"12":31,"12L":32,"13":33,"14":34,"15":35,"16":36,"17":37}


def profile(name, sdk, abi):
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]{0,39}", name):
        raise ValueError("target name")
    if type(sdk) is not int or not 21 <= sdk <= 99:
        raise ValueError("Android API level 21–99 required")
    if not isinstance(abi, list) or not abi or any(a not in ALIASES for a in abi) or len(abi)!=len(set(abi)):
        raise ValueError("provide supported ABIs, preferred first")
    return dict(sdk=sdk, abi=abi)


def apply(config, data):
    active = data.get("active")
    if active:
        target = data["profiles"][active]
        config.update(profile(active, target["sdk"], target["abi"]))
    return config


def tags(text):
    return {a for a,pat in ALIASES.items()
            if re.search(r"(?<![a-z0-9])(?:"+pat+r")(?![a-z0-9])", text, re.I)}


def rank(text, abis, sdk):
    """Return None for a known mismatch. Break no ties between editions."""
    floor = 0
    minimum = re.search(r"\bAndroid\s*(\d+(?:\.\d+)?L?)\s*\+", text, re.I)
    if minimum:
        floor = API.get(minimum[1].upper())
        if floor is None or floor > sdk:
            return None
    floor_api = re.search(r"\b(?:api|minSdk(?:Version)?)\s*[-_:= ]*\s*(\d{2})\b",text,re.I)
    if floor_api:
        floor = max(floor, int(floor_api[1]))
        if floor > sdk:
            return None
    builds = tags(text)
    if builds and abis:
        for i, abi in enumerate(abis):
            if abi in builds:
                return (len(abis)+1-i, floor)
        return None
    universal = re.search(r"\b(?:universal|all abis|noarch)\b", text, re.I)
    return (int(bool(universal)), floor)


def mismatch(meta, config):
    if meta.get("minimum", 0) > config.get("sdk",35):
        return "SDK review"
    if meta.get("abi") and config.get("abi") and not set(meta["abi"]).intersection(config["abi"]):
        return "architecture review"
    return ""


def asset(files, config):
    if len(files) == 1:
        return files[0]  # Explicit single subscriptions stay reviewable.
    choices = [(rank(a["name"], config.get("abi", []), config.get("sdk",35)),a) for a in files]
    top = max((score for score,_ in choices if score is not None), default=None)
    best = [a for score,a in choices if top is not None and score == top]
    if len(best)!=1 or top == (0,0):
        raise ValueError("Select a compatible project asset")
    return best[0]
