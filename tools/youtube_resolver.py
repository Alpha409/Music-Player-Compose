"""Private yt-dlp resolver for Music Player Compose. Bind behind a private HTTPS proxy."""
import argparse
import json
import re
import subprocess
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit
from urllib.request import Request, urlopen

PLAYLIST_ID = re.compile(r"[A-Za-z0-9_-]{2,128}")
VIDEO_ID = re.compile(r"[A-Za-z0-9_-]{11}")
FORMATS = {"m4a", "webm"}
VIDEO_LABEL = re.compile(
    r"\s*[\[(](?:official (?:music )?video|official audio|music video)[)\]].*$",
    re.IGNORECASE,
)


def metadata(target, *options, timeout=35):
    result = subprocess.run(
        ["yt-dlp", "--ignore-config", "--no-warnings", "--skip-download",
         "--dump-single-json", *options, "--", target],
        capture_output=True, text=True, timeout=timeout, check=True,
    )
    return json.loads(result.stdout)


def search(text):
    result = metadata(f"ytsearch5:{text} official audio", "--flat-playlist")
    return [
        {"id": entry["id"], "title": VIDEO_LABEL.sub("", entry["title"]).strip() or entry["title"],
         "artist": entry.get("channel") or entry.get("uploader"),
         "duration": entry.get("duration")}
        for entry in result.get("entries", [])
        if entry and VIDEO_ID.fullmatch(entry.get("id") or "") and entry.get("title")
    ]


def playlist(playlist_id):
    result = metadata(
        f"https://www.youtube.com/playlist?list={playlist_id}",
        "--flat-playlist", timeout=110,
    )
    tracks = [
        {"id": entry["id"], "title": entry["title"],
         "artist": entry.get("channel") or entry.get("uploader"),
         "duration": entry.get("duration")}
        for entry in result.get("entries", [])
        if entry and VIDEO_ID.fullmatch(entry.get("id") or "") and entry.get("title")
        and entry["title"] not in ("[Private video]", "[Deleted video]")
    ]
    return {
        "name": result.get("title") or "YouTube playlist",
        "description": result.get("description"),
        "owner": result.get("channel") or result.get("uploader"),
        "tracks": tracks,
    }


def audio(video_id):
    result = metadata(
        f"https://www.youtube.com/watch?v={video_id}", "--no-playlist",
        "--format", "bestaudio[ext~='^(m4a|webm)$'][protocol=https]",
    )
    formats = [
        entry for entry in reversed(result.get("formats", []))
        if entry.get("ext") in FORMATS and entry.get("protocol") == "https"
        and entry.get("vcodec") == "none" and entry.get("acodec") not in (None, "none")
    ]
    formats.sort(key=lambda entry: entry.get("abr") or entry.get("tbr") or 0, reverse=True)
    for entry in formats:
        url = entry.get("url", "")
        parsed = urlsplit(url)
        if parsed.scheme != "https" or not (parsed.hostname or "").endswith(".googlevideo.com"):
            continue
        try:
            request = Request(url, headers={"Range": "bytes=0-1023", "Accept-Encoding": "identity"})
            with urlopen(request, timeout=3) as response:
                if response.status in (200, 206) and response.read(1):
                    return {"url": url, "extension": entry["ext"], "size": entry.get("filesize")}
        except OSError:
            continue
    return None


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        request = urlsplit(self.path)
        params = parse_qs(request.query)
        try:
            if request.path == "/search":
                text = params.get("q", [""])[0].strip()
                if not 1 <= len(text) <= 300:
                    self.reply(400, {"error": "Invalid search"})
                    return
                self.reply(200, {"tracks": search(text)})
            elif request.path == "/playlist":
                playlist_id = params.get("id", [""])[0]
                if not PLAYLIST_ID.fullmatch(playlist_id):
                    self.reply(400, {"error": "Invalid playlist ID"})
                    return
                self.reply(200, playlist(playlist_id))
            elif request.path == "/audio":
                video_id = params.get("id", [""])[0]
                if not VIDEO_ID.fullmatch(video_id):
                    self.reply(400, {"error": "Invalid video ID"})
                    return
                self.reply(200, {"audio": audio(video_id)})
            else:
                self.reply(404, {"error": "Unknown endpoint"})
        except (OSError, subprocess.SubprocessError, ValueError):
            self.reply(503, {"error": "YouTube lookup failed"})

    def reply(self, status, payload):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()
