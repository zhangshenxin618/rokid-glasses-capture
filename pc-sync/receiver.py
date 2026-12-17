"""Paired LAN receiver. Python standard library only; never executes uploaded files."""
import argparse
import hashlib
import hmac
import json
import os
from pathlib import Path, PurePosixPath
import re
import secrets
import socket
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlsplit


def target(root, record, relative):
    if not re.fullmatch(r"capture-[A-Za-z0-9_-]+", record):
        raise ValueError("Invalid record")
    parts = PurePosixPath(relative).parts
    if not parts or relative.startswith("/") or "\\" in relative or any(p in ("..", ".") or ":" in p for p in parts):
        raise ValueError("Invalid path")
    base = root.resolve() / record
    result = base.joinpath(*parts)
    if not result.resolve().is_relative_to(base.resolve()) or not base.resolve().is_relative_to(root.resolve()):
        raise ValueError("Outside recording folder")
    return result


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


class Server(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, address, root, token):
        self.root, self.token = Path(root).resolve(), token
        self.lock = threading.Lock()
        self.root.mkdir(parents=True, exist_ok=True)
        super().__init__(address, Handler)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass  # No pairing token or source content in logs.

    def reply(self, code, data):
        body = json.dumps(data, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def authorized(self):
        self.connection.settimeout(120)
        if not hmac.compare_digest(self.headers.get("Authorization", ""), "Bearer " + self.server.token):
            self.reply(401, {"error": "Pairing required"})
            return False
        return True

    def do_GET(self):
        if not self.authorized():
            return
        if self.path == "/ping":
            self.reply(200, {"service": "aixr-pc-sync", "version": 1})
        else:
            self.reply(404, {"error": "Unknown route"})

    def do_POST(self):
        if not self.authorized():
            return
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 4 * 1024 * 1024:
                raise ValueError("Invalid manifest size")
            data = json.loads(self.rfile.read(size))
            record, files = data["record"], data["files"]
            if len(files) > 20000:
                raise ValueError("Too many files")
            needed = []
            with self.server.lock:
                seen = set()
                for item in files:
                    path = target(self.server.root, record, item["file"])
                    if item["file"] in seen or not re.fullmatch("[a-f0-9]{64}", item["sha256"]) or item["bytes"] < 0:
                        raise ValueError("Invalid file manifest")
                    seen.add(item["file"])
                    if not path.is_file() or path.stat().st_size != item["bytes"] or sha(path) != item["sha256"]:
                        needed.append(item["file"])
                if self.path == "/complete":
                    if needed:
                        self.reply(409, {"error": "Files not complete", "needed": needed})
                        return
                    marker = target(self.server.root, record, "pc-sync-complete.json")
                    marker.parent.mkdir(parents=True, exist_ok=True)
                    temp = marker.with_suffix(".tmp")
                    temp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
                    os.replace(temp, marker)
                    target(self.server.root, record, "pc-sync-updating.json").unlink(missing_ok=True)
                    print("Synced:", record, "-", len(files), "files", flush=True)
                elif self.path == "/plan":
                    if needed:
                        marker = target(self.server.root, record, "pc-sync-complete.json")
                        marker.unlink(missing_ok=True)
                        pending = target(self.server.root, record, "pc-sync-updating.json")
                        pending.parent.mkdir(parents=True, exist_ok=True)
                        pending.write_text(json.dumps({"state": "updating", "needed": needed}), encoding="utf-8")
                else:
                    self.reply(404, {"error": "Unknown route"})
                    return
            self.reply(200, {"needed": needed})
        except (ValueError, KeyError, TypeError, OSError) as error:
            self.reply(400, {"error": str(error)})

    def do_PUT(self):
        if not self.authorized():
            return
        temporary = None
        try:
            parts = unquote(urlsplit(self.path).path).split("/", 3)
            if len(parts) != 4 or parts[1] != "file":
                raise ValueError("Invalid route")
            path = target(self.server.root, parts[2], parts[3])
            size = int(self.headers.get("Content-Length", "-1"))
            expected = self.headers.get("X-Content-SHA256", "")
            if not 0 <= size <= 20 * 1024**3 or not re.fullmatch("[a-f0-9]{64}", expected):
                raise ValueError("Invalid size or hash")
            path.parent.mkdir(parents=True, exist_ok=True)
            temporary = path.parent / (".upload-" + secrets.token_hex(12) + ".tmp")
            digest = hashlib.sha256()
            with temporary.open("xb") as out:
                remaining = size
                while remaining:
                    chunk = self.rfile.read(min(65536, remaining))
                    if not chunk:
                        raise ValueError("Incomplete upload")
                    out.write(chunk)
                    digest.update(chunk)
                    remaining -= len(chunk)
            if digest.hexdigest() != expected:
                raise ValueError("Checksum mismatch; retry after source is stable")
            with self.server.lock:
                os.replace(temporary, path)
            self.reply(200, {"saved": True})
        except (ValueError, OSError) as error:
            self.reply(400, {"error": str(error)})
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--folder", type=Path, default=Path(__file__).resolve().parents[2] / "rokid-synced-records")
    parser.add_argument("--port", type=int, default=8766)
    args = parser.parse_args()
    config = Path(__file__).with_name("pairing-secret.json")
    if config.exists():
        token = json.loads(config.read_text())["token"]
    else:
        token = secrets.token_urlsafe(32)
        config.write_text(json.dumps({"token": token}), encoding="utf-8")
    addresses = set(socket.gethostbyname_ex(socket.gethostname())[2])
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 9))
            addresses.add(s.getsockname()[0])
    except OSError:
        pass
    server = Server(("0.0.0.0", args.port), args.folder, token)
    print("Rokid PC Sync | Keep this window open. Ctrl+C to stop.")
    print("Save folder:", server.root)
    print("Pairing code (paste one LAN address into phone settings):")
    for address in sorted(addresses):
        if not address.startswith("127."):
            print(f"http://{address}:{args.port}|{token}")
    print("Use a trusted private Wi-Fi. Allow Private-network firewall access if prompted.", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
