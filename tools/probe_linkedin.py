import html, json, re, sys, urllib.request
import yt_dlp
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
URLS = [
 "https://www.linkedin.com/posts/the-mathworks_2_what-is-mathworks-cloud-center-activity-7151241570371948544-4Gu7",
 "https://www.linkedin.com/posts/mishalkhawaja_sendinblueviews-toronto-digitalmarketing-ugcPost-6850898786781339649-mM20",
 "https://www.linkedin.com/feed/update/urn:li:activity:7151241570371948544/",
 "https://www.linkedin.com/feed/update/urn:li:ugcPost:6850898786781339649/",
]
def urn(u):
    m = re.search(r"urn:li:(activity|ugcPost|share):(\d+)", u) or re.search(r"-(activity|ugcPost|share)-(\d+)-", u)
    return f"urn:li:{m[1]}:{m[2]}" if m else None
for u in URLS:
    print("=" * 70, "\n", u)
    try:
        with yt_dlp.YoutubeDL({"quiet": True, "noplaylist": True}) as y:
            i = y.extract_info(u, download=False)
        print("  yt-dlp OK:", i.get("title"), len(i.get("formats") or []))
    except Exception as e:
        print("  yt-dlp ERROR:", str(e)[:160])
    for kind in ("activity", "ugcPost", "share"):
        n = urn(u)
        if not n: break
        cand = re.sub(r"urn:li:\w+:", f"urn:li:{kind}:", n)
        emb = f"https://www.linkedin.com/embed/feed/update/{cand}"
        try:
            r = urllib.request.urlopen(urllib.request.Request(emb, headers={"User-Agent": UA}), timeout=20)
            page = r.read().decode("utf-8", "replace")
            m = re.search(r'<video[^>]+data-sources="([^"]+)"', page)
            t = re.search(r'<title>([^<]*)</title>', page)
            if m:
                src = json.loads(html.unescape(m[1]))
                print(f"  embed {kind}: OK title={t[1][:60] if t else ''!r} sources={[ (s.get('data-bitrate'), s.get('type')) for s in src]}")
                break
            else:
                print(f"  embed {kind}: page {r.status}, no video tag ({len(page)} bytes) title={t[1][:60] if t else ''!r}")
        except Exception as e:
            print(f"  embed {kind}: ERROR {str(e)[:120]}")
