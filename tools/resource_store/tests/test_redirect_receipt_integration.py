from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from tools.headless_chromium.headless_chromium.fetcher import _persist_redirect_response
from tools.resource_store.identity_store import IdentityRegistry
from tools.resource_store.receipt_store import read_payload


class RedirectReceiptIntegrationTests(unittest.TestCase):
    def test_redirect_response_is_written_as_its_own_receipt_and_payload(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            requested_url = "https://example.com/start"
            event = {
                "url": requested_url,
                "status": 302,
                "headers": [
                    {"name": "Location", "value": "https://example.com/final"},
                    {"name": "Content-Type", "value": "text/plain"},
                ],
                "body": b"redirect response body",
                "request_method": "GET",
                "request_headers": None,
                "received_at": "2026-12-13T12:00:00+00:00",
                "redirect_chain": [requested_url],
                "body_capture_boundary": "playwright-api-response-body",
                "media_type": "text/plain",
                "content_encoding_observation": None,
                "capture_agent": "headless-chromium-validation-test",
            }
            registry = IdentityRegistry(root)
            receipt_id, payload = _persist_redirect_response(
                root, registry, requested_url, event, []
            )
            restored = read_payload(root / "payloads", payload.payload_id)
            self.assertEqual(restored, event["body"])
            receipt_path = root / "receipts" / f"{receipt_id}.html"
            source = receipt_path.read_text(encoding="utf-8")
            self.assertIn('data-field="response-request-url"', source)
            self.assertIn('data-field="response-status"', source)
            self.assertIn(">302<", source)
            self.assertIn("playwright-api-response-body", source)
            self.assertIn(payload.payload_id, source)


if __name__ == "__main__":
    unittest.main()
