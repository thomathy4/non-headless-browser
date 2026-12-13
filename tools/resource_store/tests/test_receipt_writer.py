from __future__ import annotations

import hashlib
import tempfile
import unittest
from pathlib import Path

from tools.resource_store.identity_store import IdentityRegistry
from tools.resource_store.receipt_store import read_payload, write_payload, PayloadStoreError
from tools.resource_store.receipt_writer import write_receipt


class ReceiptWriterTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.registry = IdentityRegistry(self.root)
        self.site_id = self.registry.site_id_for_url("https://example.com/")
        self.resource_id = self.registry.resource_id_for_url("https://example.com/")
        self.locator_id = self.registry.locator_for_url("https://example.com/")["locator_id"]

    def tearDown(self):
        self.temp.cleanup()

    def write_one(self, body=b"<h1>hello</h1>", **overrides):
        payload = write_payload(self.root / "payloads", body)
        values = {
            "site_id": self.site_id,
            "resource_id": self.resource_id,
            "locator_id": self.locator_id,
            "requested_url": "https://example.com/",
            "response_request_url": "https://example.com/",
            "final_url": "https://example.com/",
            "redirect_chain": ["https://example.com/"],
            "request_method": "GET",
            "request_headers": [
                {"name": "Accept", "value": "text/html"},
                {"name": "Cookie", "value": "session=secret"},
                {"name": "X-Trace", "value": "one"},
                {"name": "X-Trace", "value": "two"},
            ],
            "received_at": "2026-12-13T12:00:00+00:00",
            "response_status": 200,
            "response_headers": [
                {"name": "Content-Type", "value": "text/html; charset=utf-8"},
                {"name": "Set-Cookie", "value": "secret=one"},
                {"name": "X-Trace", "value": "response"},
            ],
            "media_type": "text/html",
            "body": body,
            "body_capture_boundary": "playwright-response-body",
            "content_encoding_observation": None,
            "payload_reference": payload,
            "capture_scope": "main_document_only",
            "capture_agent": "headless-chromium-validation/0.1; Playwright 1.66.0",
        }
        values.update(overrides)
        return write_receipt(self.root, **values)

    def test_receipt_records_exact_body_digest_and_payload_link(self):
        body = b"\x00\xfforiginal bytes"
        reference = self.write_one(body)
        source = Path(reference.path).read_text(encoding="utf-8")
        self.assertIn('data-record-kind="resource-receipt"', source)
        self.assertIn('data-schema-version="0.2.0"', source)
        self.assertIn(f'data-field="body-byte-length" data-state="observed">{len(body)}', source)
        self.assertIn(hashlib.sha256(body).hexdigest(), source)
        self.assertIn('data-field="payload-id"', source)
        self.assertIn("../payloads/", source)
        self.assertEqual(read_payload(self.root / "payloads", source.split('data-field="payload-id"')[1].split(">")[1].split("<")[0]), body)

    def test_sensitive_header_values_are_redacted_and_repeated_headers_preserved(self):
        reference = self.write_one()
        source = Path(reference.path).read_text(encoding="utf-8")
        self.assertNotIn("session=secret", source)
        self.assertNotIn("secret=one", source)
        self.assertIn('data-header-name="Cookie"', source)
        self.assertIn('data-header-name="Set-Cookie"', source)
        self.assertEqual(source.count('data-header-name="X-Trace"'), 3)

    def test_unknown_header_and_encoding_observations_are_explicit(self):
        reference = self.write_one(request_headers=None, response_headers=None)
        source = Path(reference.path).read_text(encoding="utf-8")
        self.assertIn('data-field="request-headers" data-state="unknown"', source)
        self.assertIn('data-field="response-headers" data-state="unknown"', source)
        self.assertIn('data-field="content-encoding-observation" data-state="unknown"', source)

    def test_incomplete_receipt_can_record_unretained_payload(self):
        reference = self.write_one(
            payload_reference=None,
            receipt_state="incomplete",
            incomplete_reason="Local storage was unavailable.",
        )
        source = Path(reference.path).read_text(encoding="utf-8")
        self.assertIn('data-field="payload-id" data-state="not-retained"', source)
        self.assertIn('data-field="receipt-state" data-state="observed">incomplete', source)
        self.assertIn("Local storage was unavailable.", source)

    def test_complete_receipt_requires_retained_payload(self):
        with self.assertRaises(ValueError):
            self.write_one(payload_reference=None)

    def test_mismatched_payload_reference_is_rejected(self):
        payload = write_payload(self.root / "payloads", b"different")
        with self.assertRaises(PayloadStoreError):
            self.write_one(b"original", payload_reference=payload)

    def test_receipt_is_create_only(self):
        self.write_one(receipt_id="rc-" + "a" * 32)
        with self.assertRaises(PayloadStoreError):
            self.write_one(receipt_id="rc-" + "a" * 32)

    def test_redirect_chain_endpoints_must_match(self):
        with self.assertRaises(ValueError):
            self.write_one(redirect_chain=["https://other.example/"])

    def test_receipt_requires_timezone_aware_timestamp(self):
        with self.assertRaises(ValueError):
            self.write_one(received_at="2026-12-13T12:00:00")

    def test_invalid_site_or_resource_ids_are_rejected(self):
        with self.assertRaises(PayloadStoreError):
            self.write_one(site_id="site-example")


if __name__ == "__main__":
    unittest.main()


    def test_redirect_receipt_links_prior_response_receipts(self):
        prior_id = "rc-" + "b" * 32
        final_url = "https://example.com/final"
        site_id = self.registry.site_id_for_url(final_url)
        resource_id = self.registry.resource_id_for_url(final_url, site_id)
        locator_id = self.registry.locator_for_url(final_url)["locator_id"]
        reference = self.write_one(
            site_id=site_id,
            resource_id=resource_id,
            locator_id=locator_id,
            requested_url="https://example.com/start",
            response_request_url=final_url,
            final_url=final_url,
            redirect_chain=["https://example.com/start", final_url],
            redirect_receipt_ids=[prior_id],
        )
        source = Path(reference.path).read_text(encoding="utf-8")
        self.assertIn('data-field="response-request-url"', source)
        self.assertIn("https://example.com/final", source)
        self.assertIn('data-field="redirect-receipt-ids"', source)
        self.assertIn(prior_id, source)
