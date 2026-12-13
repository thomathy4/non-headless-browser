from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from tools.resource_store.identity_store import (
    IdentityRegistry,
    normalize_host,
    normalize_resource_url,
)
from tools.resource_store.receipt_store import PayloadStoreError


class IdentityRegistryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.registry = IdentityRegistry(self.root)

    def tearDown(self):
        self.temp.cleanup()

    def test_site_identity_is_stable_across_scheme_and_port(self):
        first = self.registry.site_id_for_url("https://Example.com/")
        second = self.registry.site_id_for_url("http://example.com:8080/path")
        self.assertEqual(first, second)
        self.assertRegex(first, r"^s-[0-9a-f]{32}$")

    def test_resource_identity_is_stable_across_registry_instances(self):
        first = self.registry.resource_id_for_url("https://example.com/a")
        second = IdentityRegistry(self.root).resource_id_for_url("https://example.com/a")
        self.assertEqual(first, second)
        self.assertRegex(first, r"^r-[0-9a-f]{32}$")

    def test_fragment_does_not_create_a_new_resource_identity(self):
        first = self.registry.resource_id_for_url("https://example.com/page#one")
        second = self.registry.resource_id_for_url("https://example.com/page#two")
        self.assertEqual(first, second)

    def test_query_and_path_are_part_of_resource_locator(self):
        base = self.registry.resource_id_for_url("https://example.com/page")
        query = self.registry.resource_id_for_url("https://example.com/page?q=1")
        path = self.registry.resource_id_for_url("https://example.com/other")
        self.assertEqual(len({base, query, path}), 3)

    def test_different_hosts_have_different_site_identities(self):
        first = self.registry.site_id_for_url("https://example.com/")
        second = self.registry.site_id_for_url("https://example.org/")
        self.assertNotEqual(first, second)

    def test_supplied_site_id_must_match_resource_host(self):
        site_id = self.registry.site_id_for_url("https://example.com/")
        with self.assertRaises(PayloadStoreError):
            self.registry.resource_id_for_url("https://example.org/a", site_id)

    def test_idn_hostname_is_normalized(self):
        self.assertEqual(normalize_host("https://BÜCHER.example/"), "xn--bcher-kva.example")
        self.assertEqual(
            normalize_resource_url("HTTPS://BÜCHER.example:443/a#fragment"),
            "https://xn--bcher-kva.example/a",
        )

    def test_ipv6_literal_is_normalized_and_bracketed_in_resource_url(self):
        self.assertEqual(normalize_host("https://[2001:0db8:0:0::1]/"), "2001:db8::1")
        self.assertEqual(
            normalize_resource_url("HTTPS://[2001:0db8:0:0::1]:443/a#part"),
            "https://[2001:db8::1]/a",
        )

    def test_credentials_and_non_http_schemes_are_rejected(self):
        with self.assertRaises(ValueError):
            normalize_host("https://user:pass@example.com/")
        with self.assertRaises(ValueError):
            normalize_resource_url("file:///tmp/a")

    def test_identity_records_are_html_and_do_not_contain_executable_markup(self):
        self.registry.resource_id_for_url("https://example.com/a")
        files = list((self.root / "identities").rglob("*.html"))
        self.assertEqual(len(files), 2)
        for path in files:
            source = path.read_text(encoding="utf-8").lower()
            self.assertIn("<!doctype html>", source)
            self.assertNotIn("<script", source)
            self.assertNotIn("onclick=", source)

    def test_tampered_site_mapping_is_rejected(self):
        self.registry.site_id_for_url("https://example.com/")
        path = next((self.root / "identities" / "sites").glob("*.html"))
        source = path.read_text(encoding="utf-8")
        path.write_text(source.replace("example.com", "evil.example"), encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            self.registry.site_id_for_url("https://example.com/")

    def test_active_markup_in_identity_mapping_is_rejected(self):
        self.registry.site_id_for_url("https://example.com/")
        path = next((self.root / "identities" / "sites").glob("*.html"))
        source = path.read_text(encoding="utf-8")
        path.write_text(source.replace("</body>", "<script>bad()</script></body>"), encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            self.registry.site_id_for_url("https://example.com/")


if __name__ == "__main__":
    unittest.main()
