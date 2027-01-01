import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import check_live_page as live  # noqa: E402

PAGE = live.PAGES["/j/1check"].read_bytes()
CERTS = "AB:01,CD:02"
LINKS = b'[{"target": {"sha256_cert_fingerprints": ["AB:01", "CD:02"]}}]'


class LivePageTest(unittest.TestCase):
    def setUp(self):
        self.page = (200, {}, PAGE)
        self.other_pages = {path: (200, {}, page.read_bytes()) for path, page in live.PAGES.items() if path != "/j/1check"}
        self.links = [(200, {}, LINKS)]
        test = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                if self.path == "/j/1check":
                    status, headers, body = test.page
                elif self.path in test.other_pages:
                    status, headers, body = test.other_pages[self.path]
                elif self.path == "/j/other":
                    status, headers, body = 200, {}, PAGE
                else:
                    # The last answer stays, the ones before it stand for an older version.
                    status, headers, body = test.links.pop(0) if len(test.links) > 1 else test.links[0]
                self.send_response(status)
                for name, value in headers.items():
                    self.send_header(name, value)
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        self.server = HTTPServer(("127.0.0.1", 0), Handler)
        self.base = f"http://127.0.0.1:{self.server.server_port}"
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def test_the_right_page_passes(self):
        self.assertEqual(([], []), live.live_problems(self.base, CERTS))
        self.links = [(404, {}, b"")]
        self.assertEqual(([], []), live.live_problems(self.base, ""))

    def test_every_difference_is_a_problem(self):
        for page, links, certs, message in (
            ((200, {}, PAGE + b"<script></script>"), (200, {}, LINKS), CERTS, "differs"),
            ((302, {"Location": "/j/other"}, b""), (200, {}, LINKS), CERTS, "answers 302"),
            ((403, {}, b""), (200, {}, LINKS), CERTS, "answers 403"),
            ((200, {"Set-Cookie": "a=b"}, PAGE), (200, {}, LINKS), CERTS, "cookie"),
            ((200, {}, PAGE), (404, {}, b""), CERTS, "assetlinks.json answers 404"),
            ((200, {}, PAGE), (200, {}, LINKS), "AB:01", "other fingerprints"),
            ((200, {}, PAGE), (200, {}, b"{}"), CERTS, "other fingerprints"),
            ((200, {}, PAGE), (200, {}, LINKS), "", "no fingerprint is set"),
        ):
            with self.subTest(message):
                self.page, self.links = page, [links]
                problems, _ = live.live_problems(self.base, certs)
                self.assertEqual(1, len(problems))
                self.assertIn(message, problems[0])

    def test_the_other_pages_are_checked_too(self):
        self.assertEqual({"/delete-account", "/privacy", "/terms"}, set(self.other_pages))
        for path, right in list(self.other_pages.items()):
            with self.subTest(path):
                self.other_pages[path] = (404, {}, b"")
                self.assertEqual([f"{path} answers 404"], live.live_problems(self.base, CERTS)[0])
                self.other_pages[path] = (200, {}, PAGE)
                self.assertEqual([f"{path} differs from web{path}/index.html"], live.live_problems(self.base, CERTS)[0])
                self.other_pages[path] = right

    def test_error_reports_to_cloudflare_are_only_a_warning(self):
        self.page = (200, {"NEL": "{}"}, PAGE)
        problems, warnings = live.live_problems(self.base, CERTS)
        self.assertEqual([], problems)
        self.assertIn("Network Error Logging", warnings[0])

    def test_it_waits_for_a_new_version_but_not_forever(self):
        self.links = [(404, {}, b""), (200, {}, b"[]"), (200, {}, LINKS)]
        self.assertEqual([], live.wait_until_live(self.base, CERTS, seconds=5, pause=0.01)[0])
        self.assertTrue(live.wait_until_live(self.base, "AB:01", seconds=0.05, pause=0.01)[0])

    def test_an_address_that_does_not_answer_is_named(self):
        self.server.shutdown()
        self.server.server_close()
        self.assertIn("does not answer", live.live_problems(self.base, CERTS)[0][0])


if __name__ == "__main__":
    unittest.main()
