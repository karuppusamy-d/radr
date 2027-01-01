import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import check_invite_page as check  # noqa: E402

HTML = check.PAGE.read_text()


class InvitePageTest(unittest.TestCase):
    def test_the_page_and_the_template_in_the_repository_pass(self):
        for page in check.PAGES.values():
            self.assertEqual([], check.page_problems(page.read_text()))
        self.assertEqual(0, check.main())

    def test_everything_that_loads_or_sends_is_refused(self):
        for added in (
            "<script>fetch('/x')</script>",
            '<script src="https://example.org/a.js"></script>',
            '<img src="/pixel.gif" alt="">',
            '<img srcset="//example.org/a.png">',
            '<iframe src="/"></iframe>',
            '<form action="/"><input></form>',
            '<video poster="/a.png"></video>',
            "<svg><image href='/a.png'/></svg>",
            '<link rel="stylesheet" href="/a.css">',
            '<link rel="preconnect" href="https://example.org">',
            '<meta http-equiv="refresh" content="0; url=https://example.org">',
            '<p onclick="alert(1)">x</p>',
            "<p style=\"background: url('/a.png')\">x</p>",
            '<a href="javascript:alert(1)" rel="noreferrer">x</a>',
            '<a href="https://example.org/" rel="noreferrer">x</a>',
            '<a href="https://play.google.com/store/apps/details?id=net.techbuz.ridehud">x</a>',
            '<a href="https://play.google.com/store/apps/details?id=net.techbuz.ridehud" rel="noreferrer" ping="/p">x</a>',
            '<base href="https://example.org/">',
            '<a href="mailto:someone@example.org" rel="noreferrer">x</a>',
        ):
            with self.subTest(added):
                self.assertNotEqual([], check.page_problems(HTML.replace("</main>", added + "</main>")))

    def test_a_changed_style_or_policy_is_refused(self):
        self.assertTrue(check.page_problems(HTML.replace("margin: 0;", "margin: 1px;", 1)))
        self.assertTrue(check.page_problems(HTML.replace("default-src 'none'", "default-src *")))
        self.assertTrue(check.page_problems(HTML.replace("no-referrer", "origin")))

    # The right hash alone does not make a style harmless.
    def test_a_style_that_loads_is_refused_with_its_own_hash(self):
        start, end = HTML.index("<style>") + 7, HTML.index("</style>")
        style = HTML[start:end] + "body { background: url(/a.png); }\n"
        html = HTML[:start] + style + HTML[end:]
        self.assertIn("the style can load something", check.page_problems(html.replace(check.policy_for(HTML[start:end]), check.policy_for(style))))

    def test_the_template_keeps_its_placeholder_and_the_package(self):
        text = check.ASSET_LINKS.read_text()
        self.assertEqual([], check.asset_links_problems(text, "net.techbuz.ridehud"))
        self.assertTrue(check.asset_links_problems(text, "net.example"))
        self.assertTrue(check.asset_links_problems(text.replace("REPLACE_WITH_", "AA:BB:"), "net.techbuz.ridehud"))


if __name__ == "__main__":
    unittest.main()
