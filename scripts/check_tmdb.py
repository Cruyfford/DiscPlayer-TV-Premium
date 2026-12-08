import os,re,json,sys
from urllib.request import Request,urlopen
from urllib.parse import urlencode
from urllib.error import HTTPError
token=os.environ.get("TMDB_API_TOKEN","").strip()
if not token:
    print("TMDB_API_TOKEN not configured; APK uses manual key")
    sys.exit(0)
url="https://api.themoviedb.org/3/configuration"
headers={"Accept":"application/json"}
if re.fullmatch(r"[a-fA-F0-9]{32}",token):url+="?"+urlencode({"api_key":token})
else:headers["Authorization"]="Bearer "+token
try:
    with urlopen(Request(url,headers=headers),timeout=20) as r:
        assert json.load(r).get("images")
    print("TMDB key verified: HTTP 200")
except HTTPError as e:
    print("TMDB verification failed: HTTP",e.code);sys.exit(1)
except Exception:
    print("TMDB verification failed: network or response error");sys.exit(1)
