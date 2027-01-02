"""Public, bounded conditional metadata reads. Never cache Telegram data or APKs here."""
from pathlib import Path
import hashlib,json,os,re,subprocess as sp,tempfile,time,zlib
from common import R,CACHE,limits,need

DIR=R/"listings"
TAG=re.compile(rb'(?:W/)?"[\x21\x23-\x7e]{1,256}"')
MAX=8_500_000


def restore(path, cap):
    if not path.is_file() or path.is_symlink() or path.stat().st_size>MAX+1024:
        return None
    try:
        tag,h,data=path.read_bytes().split(b"\n",2)
        obj=zlib.decompressobj()
        body=obj.decompress(data,cap+1)
        if (TAG.fullmatch(tag) and obj.eof and not obj.unused_data and 0<len(body)<=cap and
                hashlib.sha256(tag+b"\n"+body).hexdigest().encode()==h):
            return tag,body
    except (OSError,ValueError,zlib.error):
        pass
    return None


def get(endpoint,cap,seconds):
    need((re.fullmatch(r"https://api\.github\.com/repositories/[0-9]{1,18}",endpoint) or endpoint.startswith(("https://api.github.com/repos/","https://api.github.com/search/repositories?q=","https://f-droid.org/api/v1/packages/",
                              "https://www.rockmods.net/apps/","https://www.rockmods.net/download/"))) and 0<cap<=MAX,"listing endpoint")
    DIR.mkdir(mode=0o700,exist_ok=True)
    need(not DIR.is_symlink() and not DIR.stat().st_mode&0o077,"private listings required")
    path=DIR/(hashlib.sha256(endpoint.encode()).hexdigest()+".etag")
    old=restore(path,cap)
    with tempfile.TemporaryDirectory(dir=DIR) as td:
        tagfile=Path(td)/"validator"
        cmd=["/usr/bin/curl","-q","--proto","=https","--compressed","--max-time",str(seconds),
             "--connect-timeout","6","-fsS","--max-filesize",str(cap),"--etag-save",str(tagfile),
             "--write-out","%{response_code}"]
        if old:
            cmd+=["-H","If-None-Match: "+old[0].decode("ascii")]
        raw=sp.check_output(cmd+[endpoint],timeout=seconds+3,stderr=sp.DEVNULL)
        if raw==b"304" and old:
            return old[1]
        body=raw[:-3]
        # Return only a canonical GitHub repository ID. Never follow arbitrary redirects.
        if raw[-3:] in (b"301",b"308") and re.fullmatch(r"https://api\.github\.com/repos/[\w.-]+/[\w.-]+",endpoint):
            url=json.loads(body).get("url","")
            need(re.fullmatch(r"https://api\.github\.com/repositories/[0-9]{1,18}",url),"repository address")
            return json.dumps(dict(moved=url)).encode()
        need(raw[-3:]==b"200" and 0<len(body)<=cap,"listing failed")
        tag=tagfile.read_bytes().strip() if tagfile.is_file() else b""
        if TAG.fullmatch(tag) and old!=(tag,body):
            h=hashlib.sha256(tag+b"\n"+body).hexdigest().encode()
            tmp=tagfile.with_name("next")
            tmp.write_bytes(tag+b"\n"+h+b"\n"+zlib.compress(body,2))
            os.replace(tmp,path)
        return body


def release(endpoint,session):
    if endpoint not in session:
        try:
            session[endpoint]=json.loads(get(endpoint,MAX,14))
        except (sp.SubprocessError,ValueError,OSError):
            session[endpoint]=None
            raise
    need(isinstance(session[endpoint],dict),"provider unavailable")
    return session[endpoint]


def tidy(cfg):
    """Lease held. Only disposable validators and abandoned curl partials qualify."""
    now=time.time()
    freed=0
    files=[]
    if DIR.is_dir() and not DIR.is_symlink():
        files=[f for f in DIR.glob("*.etag") if re.fullmatch(r"[a-f0-9]{64}\.etag",f.name)
               and not f.is_symlink() and f.is_file()]
    used=0
    for path in sorted(files,key=lambda f:f.stat().st_mtime,reverse=True):
        st=path.stat()
        if now-st.st_mtime>cfg["metadataDays"]*86400 or used+st.st_size>cfg["metadataMiB"]*1048576:
            path.unlink(missing_ok=True)
            freed+=st.st_size
        else:
            used+=st.st_size
    for path in CACHE.glob("*.part"):
        if (not path.is_symlink() and path.is_file() and re.fullmatch(r"[a-f0-9]{64}\.part",path.name)
                and now-path.stat().st_mtime>cfg["partialDays"]*86400):
            freed+=path.stat().st_size
            path.unlink(missing_ok=True)
    return freed
