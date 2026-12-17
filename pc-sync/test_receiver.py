import hashlib
import json
from pathlib import Path
import tempfile
import threading
import unittest
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from receiver import Server, target

TOKEN = "offline-test-pairing-token-0000000000000000"


class ReceiverTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.server = Server(("127.0.0.1", 0), self.temp.name, TOKEN)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.server.server_port}"

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.temp.cleanup()

    def request(self, path, method="GET", data=None, token=TOKEN, digest=None):
        headers = {"Authorization": "Bearer " + token}
        if isinstance(data, dict):
            data = json.dumps(data).encode()
        if digest:
            headers["X-Content-SHA256"] = digest
        with urlopen(Request(self.base + path, data=data, method=method, headers=headers), timeout=5) as response:
            return json.load(response)

    def manifest(self):
        return {"record": "capture-test", "files": [{"file": "video.mp4", "bytes": 3, "sha256": hashlib.sha256(b"123").hexdigest()}]}

    def test_authentication_required(self):
        with self.assertRaises(HTTPError) as error:
            self.request("/ping", token="wrong")
        self.assertEqual(error.exception.code, 401)
        self.assertEqual(self.request("/ping")["service"], "aixr-pc-sync")

    def test_incremental_upload_and_verified_complete(self):
        manifest = self.manifest()
        self.assertEqual(self.request("/plan", "POST", manifest)["needed"], ["video.mp4"])
        self.request("/file/capture-test/video.mp4", "PUT", b"123", digest=manifest["files"][0]["sha256"])
        self.assertEqual(self.request("/plan", "POST", manifest)["needed"], [])
        self.request("/complete", "POST", manifest)
        self.assertEqual((Path(self.temp.name) / "capture-test/video.mp4").read_bytes(), b"123")
        self.assertTrue((Path(self.temp.name) / "capture-test/pc-sync-complete.json").is_file())
        self.assertFalse((Path(self.temp.name) / "capture-test/pc-sync-updating.json").exists())

    def test_checksum_failure_preserves_previous_file(self):
        manifest = self.manifest()
        self.request("/file/capture-test/video.mp4", "PUT", b"123", digest=manifest["files"][0]["sha256"])
        with self.assertRaises(HTTPError):
            self.request("/file/capture-test/video.mp4", "PUT", b"bad", digest=manifest["files"][0]["sha256"])
        folder = Path(self.temp.name) / "capture-test"
        self.assertEqual((folder / "video.mp4").read_bytes(), b"123")
        self.assertEqual(list(folder.glob(".upload*")), [])

    def test_missing_files_cannot_be_marked_complete(self):
        with self.assertRaises(HTTPError) as error:
            self.request("/complete", "POST", self.manifest())
        self.assertEqual(error.exception.code, 409)

    def test_paths_cannot_escape_record(self):
        for path in ("../secret", "/absolute", "C:/secret", "nested/../../secret", "nested\\secret"):
            with self.assertRaises(ValueError):
                target(Path(self.temp.name), "capture-test", path)
        with self.assertRaises(ValueError):
            target(Path(self.temp.name), "../outside", "file")

    def test_changed_source_invalidates_completed_marker(self):
        manifest = self.manifest()
        self.request("/file/capture-test/video.mp4", "PUT", b"123", digest=manifest["files"][0]["sha256"])
        self.request("/complete", "POST", manifest)
        manifest["files"][0]["sha256"] = hashlib.sha256(b"456").hexdigest()
        self.request("/plan", "POST", manifest)
        folder = Path(self.temp.name) / "capture-test"
        self.assertFalse((folder / "pc-sync-complete.json").exists())
        self.assertTrue((folder / "pc-sync-updating.json").is_file())


if __name__ == "__main__":
    unittest.main()
