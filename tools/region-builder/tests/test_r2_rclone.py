"""The image's real rclone against a local fake of R2's S3 API that, like R2, returns X-Amz-Version-Id on uploads and answers 501 Not Implemented to any request with a versionId parameter: the probe and a multipart pack upload must both pass without ever sending one."""

from __future__ import annotations

import hashlib
import os
import shutil
import threading
import urllib.parse
import uuid
from email.utils import formatdate
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Iterator

import pytest

from ridehud_region_builder import publish

pytestmark = pytest.mark.skipif(shutil.which("rclone") is None, reason="rclone not installed (run tests in the image)")


class FakeR2(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    objects: dict[str, bytes]
    uploads: dict[str, dict[int, bytes]]
    versioned: list[str]
    deny_put: bool

    def log_message(self, *args: object) -> None:
        pass

    def _reply(self, code: int, body: bytes = b"", headers: dict[str, str] | None = None, length: int | None = None) -> None:
        self.send_response(code)
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(body) if length is None else length))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _request(self) -> tuple[str, dict[str, list[str]], bytes] | None:
        url = urllib.parse.urlsplit(self.path)
        query = urllib.parse.parse_qs(url.query, keep_blank_values=True)
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if "versionId" in query:
            self.versioned.append(f"{self.command} {self.path}")
            self._reply(501, headers={"Content-Type": "text/plain;charset=UTF-8"})
            return None
        return urllib.parse.unquote(url.path.lstrip("/")), query, body

    def do_PUT(self) -> None:
        if (req := self._request()) is None:
            return
        if self.deny_put:
            return self._reply(403, b"<Error><Code>AccessDenied</Code><Message>Access Denied</Message></Error>",
                               {"Content-Type": "application/xml"})
        path, query, body = req
        etag = f'"{hashlib.md5(body).hexdigest()}"'
        if "partNumber" in query:
            self.uploads[query["uploadId"][0]][int(query["partNumber"][0])] = body
            return self._reply(200, headers={"ETag": etag})
        self.objects[path] = body
        self._reply(200, headers={"ETag": etag, "X-Amz-Version-Id": uuid.uuid4().hex})

    def do_POST(self) -> None:
        if (req := self._request()) is None:
            return
        path, query, _ = req
        if "uploads" in query:
            upload_id = uuid.uuid4().hex
            self.uploads[upload_id] = {}
            xml = f"<InitiateMultipartUploadResult><UploadId>{upload_id}</UploadId></InitiateMultipartUploadResult>"
            return self._reply(200, xml.encode(), {"Content-Type": "application/xml"})
        parts = self.uploads.pop(query["uploadId"][0])
        self.objects[path] = b"".join(parts[n] for n in sorted(parts))
        etag = hashlib.md5(b"".join(hashlib.md5(parts[n]).digest() for n in sorted(parts))).hexdigest()
        xml = f'<CompleteMultipartUploadResult><ETag>"{etag}-{len(parts)}"</ETag></CompleteMultipartUploadResult>'
        self._reply(200, xml.encode(), {"Content-Type": "application/xml", "X-Amz-Version-Id": uuid.uuid4().hex})

    def do_HEAD(self) -> None:
        if (req := self._request()) is None:
            return
        body = self.objects.get(req[0])
        if body is None:
            return self._reply(404)
        self._reply(200, headers={"ETag": f'"{hashlib.md5(body).hexdigest()}"', "Last-Modified": formatdate(usegmt=True)},
                    length=len(body))

    def do_GET(self) -> None:
        if (req := self._request()) is None:
            return
        path, query, _ = req
        bucket, _, key = path.partition("/")
        if key:
            body = self.objects.get(path)
            if body is None:
                return self._reply(404, b"<Error><Code>NoSuchKey</Code></Error>", {"Content-Type": "application/xml"})
            return self._reply(200, body, {"ETag": f'"{hashlib.md5(body).hexdigest()}"', "Last-Modified": formatdate(usegmt=True)})
        prefix, delimiter = query.get("prefix", [""])[0], query.get("delimiter", [""])[0]
        contents, prefixes = [], set()
        for name, body in sorted(self.objects.items()):
            if not name.startswith(f"{bucket}/{prefix}"):
                continue
            rest = name[len(bucket) + 1 + len(prefix):]
            if delimiter and delimiter in rest:
                prefixes.add(prefix + rest.split(delimiter, 1)[0] + delimiter)
                continue
            contents.append(f"<Contents><Key>{name[len(bucket) + 1:]}</Key><LastModified>2026-12-20T00:00:00.000Z</LastModified>"
                            f"<Size>{len(body)}</Size><StorageClass>STANDARD</StorageClass></Contents>")
        common = "".join(f"<CommonPrefixes><Prefix>{p}</Prefix></CommonPrefixes>" for p in sorted(prefixes))
        xml = f"<ListBucketResult><Name>{bucket}</Name><IsTruncated>false</IsTruncated>{''.join(contents)}{common}</ListBucketResult>"
        self._reply(200, xml.encode(), {"Content-Type": "application/xml"})

    def do_DELETE(self) -> None:
        if (req := self._request()) is None:
            return
        path, query, _ = req
        if "uploadId" in query:
            self.uploads.pop(query["uploadId"][0], None)
        else:
            self.objects.pop(path, None)
        self._reply(204)


@pytest.fixture
def r2(monkeypatch: pytest.MonkeyPatch) -> Iterator[type[FakeR2]]:
    handler = type("Handler", (FakeR2,), {"objects": {}, "uploads": {}, "versioned": [], "deny_put": False})
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    monkeypatch.setenv("R2_ACCOUNT_ID", "0123456789abcdef0123456789abcdef")
    monkeypatch.setenv("R2_ACCESS_KEY_ID", "r2keyid_dummy")
    monkeypatch.setenv("R2_SECRET_ACCESS_KEY", "r2secret_dummy")
    for name in [n for n in os.environ if n.startswith(("RCLONE_", "HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy"))]:
        monkeypatch.delenv(name)
    real_env = publish._r2_env
    # a 5 MB cutoff sends a small file through the multipart path that a 250 MB pack takes on R2
    monkeypatch.setattr(publish, "_r2_env", lambda: {**real_env(), "RCLONE_CONFIG_R2_ENDPOINT": f"http://127.0.0.1:{server.server_port}",
                                                     "RCLONE_CONFIG_R2_UPLOAD_CUTOFF": "5M"})
    yield handler
    server.shutdown()
    server.server_close()


def test_the_probe_passes_and_leaves_nothing_behind(r2: type[FakeR2]) -> None:
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is True, report
    assert r2.versioned == []
    assert r2.objects == {}


def test_a_failed_write_that_persisted_the_probe_is_cleaned_up_by_real_rclone(
    r2: type[FakeR2], monkeypatch: pytest.MonkeyPatch
) -> None:
    # Dropping NO_HEAD reproduces R2's 501 on rclone's follow-up HEAD ?versionId= after PUT already stored the probe.
    base_env = publish._r2_env
    monkeypatch.setattr(publish, "_r2_env", lambda: {k: v for k, v in base_env().items() if k != "RCLONE_CONFIG_R2_NO_HEAD"})
    r2.objects["ridehud-packs/_ridehud-probe/20001220T050000Z.txt"] = b"earlier orphan\n"
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert r2.versioned, "expected rclone to hit the versioned-HEAD 501 after persisting the probe"
    assert report["steps"]["write"]["ok"] is False
    assert report["steps"]["delete"]["ok"] is True
    assert report["steps"]["delete"]["cleaned_after_failed_write"] is True
    assert report["steps"]["delete"]["leftovers_deleted"] == ["_ridehud-probe/20001220T050000Z.txt"]
    assert r2.objects == {}


def test_a_denied_write_without_persistence_accepts_missing_probe_on_real_rclone(r2: type[FakeR2]) -> None:
    r2.deny_put = True
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert report["steps"]["write"]["ok"] is False
    assert report["steps"]["delete"] == {"ok": None, "skipped": "probe not found after failed write"}
    assert report["steps"]["list"]["ok"] is True
    assert r2.objects == {}


def test_preexisting_probe_leftovers_are_cleaned_up_on_real_rclone(r2: type[FakeR2]) -> None:
    r2.objects["ridehud-packs/catalog/v1/catalog.json"] = b"{}"
    r2.objects["ridehud-packs/_ridehud-probe/20001220T050102Z.txt"] = b"orphan\n"
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is True, report
    assert report["steps"]["delete"]["leftovers_deleted"] == ["_ridehud-probe/20001220T050102Z.txt"]
    assert report["steps"]["list"]["names"] == ["catalog/"]
    assert list(r2.objects) == ["ridehud-packs/catalog/v1/catalog.json"]


@pytest.mark.parametrize("size", [1_000, 6 * 1024 * 1024], ids=["single-part", "multipart"])
def test_an_upload_is_verified_without_a_versioned_head(r2: type[FakeR2], tmp_path: Path, size: int) -> None:
    pack = tmp_path / "pack.zst"
    pack.write_bytes(os.urandom(size))
    publish._upload_one(pack, bucket="ridehud-packs", key="packs/tn/b1/pack.zst", cache_control="no-cache",
                        env=publish._r2_env(), dry_run=False)
    assert r2.versioned == []
    assert r2.objects["ridehud-packs/packs/tn/b1/pack.zst"] == pack.read_bytes()
