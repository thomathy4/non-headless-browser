from __future__ import annotations

import hashlib
import tempfile
import unittest
from pathlib import Path

from tools.resource_store.identity_store import IdentityRegistry
from tools.resource_store.local_retrieval import read_receipt, rebuild_local_indexes, retrieve_resource
from tools.resource_store.receipt_store import PayloadStoreError, write_payload
from tools.resource_store.receipt_writer import write_receipt


class LocalRetrievalTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.registry = IdentityRegistry(self.root)
        self.url = "https://example.com/document"
        self.site_id = self.registry.site_id_for_url(self.url)
        self.resource_id = self.registry.resource_id_for_url(self.url, self.site_id)
        self.locator_id = self.registry.locator_for_url(self.url)["locator_id"]

    def tearDown(self):
        self.temp.cleanup()

    def add_receipt(self, body, received_at, *, retained=True, state="complete", reason=None):
        payload = write_payload(self.root / "payloads", body) if retained else None
        return write_receipt(
            self.root,
            site_id=self.site_id,
            resource_id=self.resource_id,
            locator_id=self.locator_id,
            requested_url=self.url,
            response_request_url=self.url,
            final_url=self.url,
            redirect_chain=[self.url],
            request_method="GET",
            request_headers=None,
            received_at=received_at,
            response_status=200,
            response_headers=None,
            media_type="text/html",
            body=body,
            body_capture_boundary="test-response-body",
            content_encoding_observation=None,
            payload_reference=payload,
            capture_scope="main_document_only",
            capture_agent="local-retrieval-tests",
            receipt_state=state,
            incomplete_reason=reason,
        )

    def test_retrieve_resource_reconstructs_original_bytes_offline(self):
        body = b"\x00\xffexact received body"
        receipt = self.add_receipt(body, "2026-12-13T10:00:00+00:00")
        retrieved = retrieve_resource(self.root, self.resource_id)
        self.assertEqual(retrieved.body, body)
        self.assertEqual(retrieved.receipt_id, receipt.receipt_id)
        self.assertEqual(retrieved.locator_id, self.locator_id)
        self.assertEqual(retrieved.body_sha256, hashlib.sha256(body).hexdigest())

    def test_latest_receipt_uses_actual_timezone_order(self):
        self.add_receipt(b"older", "2026-12-13T10:00:00+00:00")
        latest = self.add_receipt(b"newer", "2026-12-13T06:00:00-05:00")
        retrieved = retrieve_resource(self.root, self.resource_id)
        self.assertEqual(retrieved.body, b"newer")
        self.assertEqual(retrieved.receipt_id, latest.receipt_id)

    def test_exact_receipt_can_be_selected(self):
        first = self.add_receipt(b"first", "2026-12-13T10:00:00+00:00")
        self.add_receipt(b"second", "2026-12-13T11:00:00+00:00")
        retrieved = retrieve_resource(self.root, self.resource_id, first.receipt_id)
        self.assertEqual(retrieved.body, b"first")

    def test_latest_unretained_receipt_is_not_silently_replaced_by_older_payload(self):
        self.add_receipt(b"older retained", "2026-12-13T10:00:00+00:00")
        self.add_receipt(
            b"newer but not retained",
            "2026-12-13T11:00:00+00:00",
            retained=False,
            state="incomplete",
            reason="Payload storage was unavailable.",
        )
        with self.assertRaises(PayloadStoreError):
            retrieve_resource(self.root, self.resource_id)

    def test_receipt_validation_checks_payload_link_and_digest(self):
        receipt = self.add_receipt(b"verified", "2026-12-13T10:00:00+00:00")
        record = read_receipt(self.root, receipt.receipt_id)
        self.assertEqual(record.fields["resource-id"], self.resource_id)
        self.assertEqual(record.fields["locator-id"], self.locator_id)
        self.assertTrue(record.payload_link.startswith("../payloads/"))

    def test_local_site_and_resource_indexes_are_rebuilt_as_html(self):
        self.add_receipt(b"document", "2026-12-13T10:00:00+00:00")
        alias_url = "https://alternate.example/document"
        alias_site_id = self.registry.site_id_for_url(alias_url)
        self.registry.associate_locator(
            alias_url,
            self.resource_id,
            relationship="alias",
            evidence="Explicitly associated URL alias for offline navigation test.",
        )
        written = rebuild_local_indexes(self.root)
        site_index = self.root / "sites" / self.site_id / "index.html"
        resource_index = self.root / "resources" / self.resource_id / "index.html"
        self.assertIn(site_index, written)
        self.assertIn(resource_index, written)
        site_source = site_index.read_text(encoding="utf-8")
        resource_source = resource_index.read_text(encoding="utf-8")
        self.assertIn(self.resource_id, site_source)
        self.assertIn("Receipt history", resource_source)
        self.assertIn(alias_url, resource_source)
        alias_site_index = self.root / "sites" / alias_site_id / "index.html"
        self.assertTrue(alias_site_index.is_file())
        self.assertIn(self.resource_id, alias_site_index.read_text(encoding="utf-8"))
        self.assertIn("../..", resource_source)
        self.assertNotIn("<script", site_source.lower())
        self.assertNotIn("<script", resource_source.lower())


if __name__ == "__main__":
    unittest.main()
