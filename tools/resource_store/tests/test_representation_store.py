from __future__ import annotations

import hashlib
import tempfile
import unittest
from pathlib import Path

from tools.resource_store.identity_store import IdentityRegistry
from tools.resource_store.local_retrieval import read_receipt, rebuild_local_indexes
from tools.resource_store.receipt_store import write_payload, PayloadStoreError
from tools.resource_store.receipt_writer import write_receipt
from tools.resource_store.representation_store import allocate_representation_id, read_representation, write_representation


class RepresentationStoreTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.registry = IdentityRegistry(self.root)
        self.url = "https://example.com/document"
        self.site_id = self.registry.site_id_for_url(self.url)
        self.resource_id = self.registry.resource_id_for_url(self.url, self.site_id)
        self.locator_id = self.registry.locator_for_url(self.url)["locator_id"]
        self.body = b"Original received bytes"
        self.payload = write_payload(self.root / "payloads", self.body)
        self.representation_id = allocate_representation_id(self.root)
        self.receipt = write_receipt(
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
            received_at="2026-12-13T12:00:00+00:00",
            response_status=200,
            response_headers=None,
            media_type="text/html",
            body=self.body,
            body_capture_boundary="test-response-body",
            content_encoding_observation=None,
            payload_reference=self.payload,
            capture_scope="main_document_only",
            capture_agent="representation-tests",
            receipt_state="complete",
            derived_representation_ids=[self.representation_id],
        )

    def tearDown(self):
        self.temp.cleanup()

    def test_representation_is_separate_and_links_to_its_source_receipt(self):
        html_document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            '<title>Text-only</title></head><body><pre>safe text</pre></body></html>'
        )
        reference = write_representation(
            self.root,
            representation_id=self.representation_id,
            source_receipt_id=self.receipt.receipt_id,
            source_body_sha256=hashlib.sha256(self.body).hexdigest(),
            derived_at="2026-12-13T12:01:00+00:00",
            derivation_method="stdlib-htmlparser-visible-text-v1",
            representation_kind="text-only",
            html_document=html_document,
        )
        document = Path(reference.document_path).read_text(encoding="utf-8")
        record = Path(reference.record_path).read_text(encoding="utf-8")
        self.assertIn('data-record-kind="derived-representation"', document)
        self.assertIn(self.receipt.receipt_id, document)
        self.assertIn(self.representation_id, document)
        self.assertIn("safe text", document)
        self.assertNotIn("<script", document.lower())
        self.assertIn('data-record-kind="representation-record"', record)
        self.assertIn(reference.document_sha256, record)
        receipt = read_receipt(self.root, self.receipt.receipt_id)
        self.assertEqual(receipt.lists["derived-representation-ids"], [self.representation_id])

    def test_resource_index_links_to_derived_representation_record(self):
        html_document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            '<title>Text-only</title></head><body><pre>safe text</pre></body></html>'
        )
        write_representation(
            self.root,
            representation_id=self.representation_id,
            source_receipt_id=self.receipt.receipt_id,
            source_body_sha256=hashlib.sha256(self.body).hexdigest(),
            derived_at="2026-12-13T12:01:00+00:00",
            derivation_method="stdlib-htmlparser-visible-text-v1",
            representation_kind="text-only",
            html_document=html_document,
        )
        rebuild_local_indexes(self.root)
        index = (self.root / "resources" / self.resource_id / "index.html").read_text(encoding="utf-8")
        self.assertIn(self.representation_id, index)
        self.assertIn("Derived representation", index)

    def test_source_digest_must_match_receipt(self):
        html_document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            '<title>Text-only</title></head><body><pre>safe text</pre></body></html>'
        )
        with self.assertRaises(PayloadStoreError):
            write_representation(
                self.root,
                representation_id=self.representation_id,
                source_receipt_id=self.receipt.receipt_id,
                source_body_sha256="0" * 64,
                derived_at="2026-12-13T12:01:00+00:00",
                derivation_method="stdlib-htmlparser-visible-text-v1",
                representation_kind="text-only",
                html_document=html_document,
            )

    def test_representation_is_create_only(self):
        html_document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            '<title>Text-only</title></head><body><pre>safe text</pre></body></html>'
        )
        values = {
            "representation_id": self.representation_id,
            "source_receipt_id": self.receipt.receipt_id,
            "source_body_sha256": hashlib.sha256(self.body).hexdigest(),
            "derived_at": "2026-12-13T12:01:00+00:00",
            "derivation_method": "stdlib-htmlparser-visible-text-v1",
            "representation_kind": "text-only",
            "html_document": html_document,
        }
        write_representation(self.root, **values)
        with self.assertRaises(PayloadStoreError):
            write_representation(self.root, **values)


if __name__ == "__main__":
    unittest.main()


    def test_tampered_representation_document_is_rejected(self):
        html_document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            '<title>Text-only</title></head><body><pre>safe text</pre></body></html>'
        )
        reference = write_representation(
            self.root,
            representation_id=self.representation_id,
            source_receipt_id=self.receipt.receipt_id,
            source_body_sha256=hashlib.sha256(self.body).hexdigest(),
            derived_at="2026-12-13T12:01:00+00:00",
            derivation_method="stdlib-htmlparser-visible-text-v1",
            representation_kind="text-only",
            html_document=html_document,
        )
        path = Path(reference.document_path)
        path.write_text(path.read_text(encoding="utf-8").replace("safe text", "tampered"), encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            read_representation(self.root, self.representation_id)
