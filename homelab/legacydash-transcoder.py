#!/usr/bin/env python3
"""LAN FFmpeg stream transcoder for LegacyDash."""
import os
import shutil
import subprocess
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

HOST = os.environ.get("TRANSCODER_HOST", "0.0.0.0")
PORT = int(os.environ.get("TRANSCODER_PORT", "8787"))
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
MAX_CLIENTS = int(os.environ.get("TRANSCODER_MAX_CLIENTS", "2"))
active = set()

class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "LegacyDashFFmpeg/1.0"

    def log_message(self, fmt, *args):
        print("%s - %s" % (self.client_address[0], fmt % args), flush=True)

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            body = b"ok\n"
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if parsed.path != "/stream":
            self.send_error(404)
            return
        source = parse_qs(parsed.query).get("url", [""])[0]
        parts = urlparse(source)
        if parts.scheme not in ("http", "https") or not parts.hostname:
            self.send_error(400, "url must be an absolute http(s) URL")
            return
        if len(active) >= MAX_CLIENTS:
            self.send_error(503, "transcoder is busy")
            return
        if not shutil.which(FFMPEG):
            self.send_error(500, "ffmpeg executable not found")
            return
        cmd = [
            FFMPEG, "-hide_banner", "-loglevel", "warning",
            # Emit encoder progress (out_time/speed) to the systemd journal so
            # slow encoding can be distinguished from source/network stalls.
            "-stats_period", "2", "-progress", "pipe:2",
            "-reconnect", "1", "-reconnect_streamed", "1",
            "-reconnect_delay_max", "5", "-hwaccel", "none",
            "-fflags", "+genpts", "-thread_queue_size", "512",
            "-analyzeduration", "10000000", "-probesize", "10000000",
            "-i", source,
            # A cast is a video request: fail instead of silently returning
            # an audio-only MPEG-TS stream that the frame displays as music.
            "-map", "0:v:0", "-map", "0:a:0?",
            "-vf", "scale=w='min(854,iw)':h='min(854,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2,fps=24",
            # Ultrafast substantially reduces CPU load on a small Proxmox VM.
            # Keep the H.264 baseline/480p-compatible output for the RK312x frame.
            "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
            "-threads", "0",
            "-pix_fmt", "yuv420p", "-profile:v", "baseline", "-level:v", "3.1",
            "-b:v", "1200k", "-maxrate", "1500k", "-bufsize", "4800k",
            "-c:a", "aac", "-b:a", "96k", "-ac", "2",
            # Reduce MPEG-TS muxer buffering and flush packets as soon as ready.
            "-muxdelay", "0", "-muxpreload", "0", "-flush_packets", "1",
            "-mpegts_flags", "+resend_headers",
            "-f", "mpegts", "pipe:1",
        ]
        process = None
        try:
            # Inherit stderr so FFmpeg probe/decoder errors are captured by systemd journal.
            process = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=None, bufsize=0)
            active.add(process)
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            self.close_connection = True
            while True:
                chunk = process.stdout.read(131072)
                if not chunk:
                    break
                self.wfile.write(chunk)
                self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass
        finally:
            if process is not None:
                try:
                    process.terminate()
                    process.wait(timeout=3)
                except Exception:
                    try:
                        process.kill()
                    except Exception:
                        pass
                active.discard(process)

if __name__ == "__main__":
    if not shutil.which(FFMPEG):
        raise SystemExit("ffmpeg not found; install it first")
    print("LegacyDash FFmpeg transcoder listening on %s:%d" % (HOST, PORT), flush=True)
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
