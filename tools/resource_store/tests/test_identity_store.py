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

    def test_query_and_path_create_distinct_initial_logical_resources(self):
        base = self.registry.resource_id_for_url("https://example.com/page")
        query = self.registry.resource_id_for_url("https://example.com/page?q=1")
        path = self.registry.resource_id_for_url("https://example.com/other")
        self.assertEqual(len({base, query, path}), 3)

    def test_resource_identity_survives_explicit_url_change_and_domain_change(self):
        resource_id = self.registry.create_resource()
        self.registry.associate_locator(
            "https://old.example/item",
            resource_id,
            relationship="canonical",
            evidence="First observed locator supplied with the resource.",
        )
        self.registry.associate_locator(
            "https://new.example/revised-item",
            resource_id,
            relationship="alias",
            evidence="Verified redirect and matching resource provenance.",
        )
        self.assertEqual(self.registry.resource_id_for_url("https://new.example/revised-item"), resource_id)
        locators = self.registry.list_locators(resource_id)
        self.assertEqual(len(locators), 2)
        self.assertEqual({item["relationship"] for item in locators}, {"canonical", "alias"})
        self.assertEqual(len(self.registry.list_resource_ids()), 1)

    def test_unknown_url_gets_new_identity_unless_explicitly_associated(self):
        first = self.registry.resource_id_for_url("https://example.com/old")
        second = self.registry.resource_id_for_url("https://example.com/new")
        self.assertNotEqual(first, second)
        alias_url = "https://example.com/alias"
        self.registry.associate_locator(
            alias_url,
            first,
            relationship="alias",
            evidence="User-confirmed URL change.",
        )
        self.assertEqual(self.registry.resource_id_for_url(alias_url), first)
        with self.assertRaises(PayloadStoreError):
            self.registry.associate_locator(
                alias_url,
                second,
                relationship="alias",
                evidence="Conflicting association must not replace the first.",
            )

    def test_resource_identity_can_have_only_one_canonical_locator(self):
        resource_id = self.registry.resource_id_for_url("https://example.com/first")
        with self.assertRaises(PayloadStoreError):
            self.registry.associate_locator(
                "https://example.com/second",
                resource_id,
                relationship="canonical",
                evidence="Attempted second canonical locator.",
            )

    def test_alias_requires_explicit_evidence(self):
        resource_id = self.registry.resource_id_for_url("https://example.com/first")
        with self.assertRaises(ValueError):
            self.registry.associate_locator(
                "https://example.com/second",
                resource_id,
                relationship="alias",
                evidence="",
            )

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

    def test_identity_and_locator_records_are_html_and_inert(self):
        self.registry.resource_id_for_url("https://example.com/a")
        files = list((self.root / "identities").rglob("*.html"))
        self.assertEqual(len(files), 3)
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

    def test_tampered_locator_mapping_is_rejected(self):
        self.registry.resource_id_for_url("https://example.com/a")
        path = next((self.root / "identities" / "locators").glob("*.html"))
        source = path.read_text(encoding="utf-8")
        path.write_text(source.replace("/a", "/evil"), encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            self.registry.resource_id_for_url("https://example.com/a")

    def test_active_markup_in_identity_mapping_is_rejected(self):
        self.registry.site_id_for_url("https://example.com/")
        path = next((self.root / "identities" / "sites").glob("*.html"))
        source = path.read_text(encoding="utf-8")
        path.write_text(source.replace("</body>", "<script>bad()</script></body>"), encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            self.registry.site_id_for_url("https://example.com/")


if __name__ == "__main__":
    unittest.main()
