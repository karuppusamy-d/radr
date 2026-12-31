#!/usr/bin/env python3
"""Checks that the public pages, such as the one behind an invite link, load nothing, run nothing and send nothing."""

import base64
import hashlib
import json
import re
import sys
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PAGE = ROOT / "web/invite/index.html"
# An address each page answers at.
PAGES = {"/j/1check": PAGE} | {f"/{name}": ROOT / f"web/{name}/index.html" for name in ("delete-account", "privacy", "terms")}
ASSET_LINKS = ROOT / "web/invite/.well-known/assetlinks.template.json"

# Everything else is refused, so that a new kind of request does not need a new rule here.
TAGS = {"html", "head", "meta", "title", "style", "body", "main", "h1", "h2", "p", "ol", "ul", "li", "a", "strong", "em", "br"}
ATTRIBUTES = {
    "html": {"lang"},
    "meta": {"charset", "http-equiv", "name", "content"},
    "a": {"class", "href", "rel"},
}
META_NAMES = {"referrer", "robots", "viewport", "color-scheme"}
# A rider has to tap a link before the browser asks for it.
LINKS = {
    "https://play.google.com/store/apps/details?id=net.techbuz.ridehud",
    "mailto:support@techbuz.net?subject=Delete%20my%20RideHud%20account",
    "mailto:support@techbuz.net",
    "https://ridehud.techbuz.net/delete-account",
    "https://ridehud.techbuz.net/privacy",
    "https://ridehud.techbuz.net/terms",
    "https://policies.google.com/privacy",
    "https://www.cloudflare.com/privacypolicy/",
    "https://stadiamaps.com/privacy-policy/",
    "https://openfreemap.org/privacy/",
}


class _Page(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.problems = []
        self.policy = None
        self.styles = []
        self.referrer = None
        self.in_style = False

    def handle_starttag(self, tag, attrs):
        attributes = {name: value or "" for name, value in attrs}
        if tag not in TAGS:
            self.problems.append(f"<{tag}> is not allowed")
        for name in attributes:
            if name not in ATTRIBUTES.get(tag, {"class"}):
                self.problems.append(f"<{tag}> has the attribute {name}")
        if tag == "meta":
            self._meta(attributes)
        if tag == "a" and (attributes.get("href") not in LINKS or "noreferrer" not in attributes.get("rel", "").split()):
            self.problems.append(f"unknown link, or one without noreferrer: {attributes.get('href')}")
        if tag == "style":
            if self.policy is None:
                self.problems.append("the policy must stand before the style")
            self.in_style = True
            self.styles.append("")

    def _meta(self, attributes):
        kind = attributes.get("http-equiv", "").lower()
        if kind == "content-security-policy" and self.policy is None:
            self.policy = attributes.get("content", "")
        elif "http-equiv" in attributes:
            self.problems.append(f"meta http-equiv {kind}")
        elif attributes.get("name") == "referrer":
            self.referrer = attributes.get("content")
        elif "name" in attributes and attributes["name"] not in META_NAMES:
            self.problems.append(f"meta {attributes['name']}")

    def handle_endtag(self, tag):
        if tag == "style":
            self.in_style = False

    def handle_data(self, data):
        if self.in_style:
            self.styles[-1] += data


def policy_for(style):
    digest = base64.b64encode(hashlib.sha256(style.encode()).digest()).decode()
    return f"default-src 'none'; style-src 'sha256-{digest}'; base-uri 'none'; form-action 'none'"


def page_problems(html):
    page = _Page()
    page.feed(html)
    page.close()
    problems = page.problems
    if len(page.styles) != 1:
        return problems + ["the page needs exactly one style element"]
    style = page.styles[0]
    if re.search(r"url|image|@import|src|expression|\\", style, re.IGNORECASE):
        problems.append("the style can load something")
    if page.policy != policy_for(style):
        problems.append(f"the Content-Security-Policy must be: {policy_for(style)}")
    if page.referrer != "no-referrer":
        problems.append("the page must not send a referrer")
    if not html.isascii():
        problems.append("the page must be ASCII")
    return problems


def asset_links_problems(text, package):
    target = json.loads(text)[0]["target"]
    problems = []
    if target["package_name"] != package:
        problems.append(f"the package must be {package}")
    # The public repository keeps the placeholder. The owner fills it in where the file is hosted.
    if any(not value.startswith("REPLACE_WITH_") for value in target["sha256_cert_fingerprints"]):
        problems.append("the template must keep its placeholder")
    return problems


def main():
    package = re.search(r'applicationId = "([^"]+)"', (ROOT / "app/build.gradle.kts").read_text()).group(1)
    problems = [f"{page.relative_to(ROOT)}: {problem}" for page in PAGES.values() for problem in page_problems(page.read_text())]
    problems += asset_links_problems(ASSET_LINKS.read_text(), package)
    for problem in problems:
        print(problem, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
