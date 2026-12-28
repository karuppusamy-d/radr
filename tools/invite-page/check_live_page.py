#!/usr/bin/env python3
"""Compares the live invite page with the repository, and waits until a new deploy has arrived everywhere."""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request

from check_invite_page import PAGE, ROOT

CONFIG = ROOT / "backend/worker/wrangler.invite.json"


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


_OPENER = urllib.request.build_opener(_NoRedirect)


def _get(url):
    request = urllib.request.Request(url, headers={"User-Agent": "ridehud-invite-page-check"})
    try:
        with _OPENER.open(request, timeout=15) as response:
            return response.status, response.headers, response.read()
    except urllib.error.HTTPError as error:
        with error:
            return error.code, error.headers, error.read()


def live_problems(base, fingerprints):
    """Returns what is wrong, and what is only worth a warning."""
    try:
        status, headers, body = _get(f"{base}/j/1check")
        links_status, _, links = _get(f"{base}/.well-known/assetlinks.json")
    except OSError as error:
        return [f"{base} does not answer: {error}"], []
    problems = []
    if status != 200:
        problems.append(f"the page answers {status}")
    elif body != PAGE.read_bytes():
        problems.append("the page differs from web/invite/index.html")
    if "Set-Cookie" in headers:
        problems.append("the page sets a cookie")
    if not fingerprints:
        if links_status != 404:
            problems.append(f"assetlinks.json answers {links_status}, although no fingerprint is set")
    elif links_status != 200:
        problems.append(f"assetlinks.json answers {links_status}")
    else:
        try:
            live = json.loads(links)[0]["target"]["sha256_cert_fingerprints"]
        except (ValueError, LookupError, TypeError):
            live = None
        if live != fingerprints.split(","):
            problems.append("assetlinks.json has other fingerprints")
    warnings = []
    if "NEL" in headers:
        warnings.append("Network Error Logging is on: after a failed request a browser may report the address, with the ride ID, to Cloudflare")
    return problems, warnings


def wait_until_live(base, fingerprints, seconds, pause=10):
    deadline = time.monotonic() + seconds
    while True:
        problems, warnings = live_problems(base, fingerprints)
        if not problems or time.monotonic() + pause > deadline:
            return problems, warnings
        print(f"Not yet: {'; '.join(problems)}", flush=True)
        time.sleep(pause)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wait", type=int, default=0, metavar="SECONDS", help="Keep trying for this long.")
    args = parser.parse_args(argv)
    base = f"https://{json.loads(CONFIG.read_text())['routes'][0]['pattern']}"
    problems, warnings = wait_until_live(base, os.environ.get("APP_CERT_SHA256", ""), args.wait)
    for warning in warnings:
        print(f"::warning::{warning}")
    for problem in problems:
        print(f"::error::{problem}")
    if not problems:
        print(f"The page is live at {base}/j/")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
