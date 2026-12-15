"""One-off check (CI): how yt-dlp reads playlists and Pinterest boards without processing every entry."""
import json, sys, yt_dlp

URLS = sys.argv[1:] or [
    "https://www.pinterest.ca/mashal0407/cool-diys/",
    "https://www.pinterest.ca/fudohub/videos/",
    "https://www.youtube.com/playlist?list=PLzMcBGfZo4-lmGWb9OYSH4pyZvVL0g3oF",
    "https://vimeo.com/channels/staffpicks",
]
for url in URLS:
    print("=" * 80, "\n", url)
    try:
        with yt_dlp.YoutubeDL({"quiet": True, "extract_flat": "in_playlist", "noplaylist": True,
                               "playlistend": 400}) as y:
            raw = y.extract_info(url, download=False, process=False)
        print("type:", raw.get("_type"), "| title:", raw.get("title"), "| extractor:", raw.get("extractor_key"))
        ents = raw.get("entries")
        if ents is None:
            print("not a list"); continue
        n = 0; kinds = {}
        for e in ents:
            n += 1
            if n > 400: break
            t = e.get("_type") or "video"
            k = "video" if (e.get("formats") or t in ("url", "url_transparent")) else "image"
            kinds[k] = kinds.get(k, 0) + 1
            if n <= 3:
                th = sorted(e.get("thumbnails") or [], key=lambda x: (x.get("width") or 0) * (x.get("height") or 0))
                print(f"  #{n} {t} {k} id={e.get('id')} title={str(e.get('title'))[:50]!r} dur={e.get('duration')} "
                      f"url={str(e.get('url') or e.get('webpage_url'))[:90]} fmts={len(e.get('formats') or [])} "
                      f"bigthumb={(th[-1].get('url') if th else None)} {th[-1].get('width') if th else ''}x{th[-1].get('height') if th else ''}")
        print("count:", n, kinds)
    except Exception as ex:
        print("ERROR", type(ex).__name__, str(ex)[:300])
