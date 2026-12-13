from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from tools.resource_store.receipt_writer import write_attempt
from tools.resource_store.receipt_store import PayloadStoreError


class AttemptWriterTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def test_blocked_attempt_is_an_html_record_linked_to_redirect_receipts(self):
        receipt_id = "rc-" + "c" * 32
        reference = write_attempt(
            self.root,
            requested_url="https://example.com/start",
            request_method="GET",
            attempted_at="2026-12-13T12:00:00+00:00",
            outcome="blocked",
            reason="Cross-origin redirect destination rejected.",
            redirect_receipt_ids=[receipt_id],
            blocked_resources=[{
                "url": "https://other.example/private",
                "reason": "Cross-origin destination",
            }],
        )
        source = Path(reference.path).read_text(encoding="utf-8")
        self.assertIn('data-record-kind="request-attempt"', source)
        self.assertIn('data-field="attempt-outcome"', source)
        self.assertIn("blocked", source)
        self.assertIn(receipt_id, source)
        self.assertIn("https://other.example/private", source)

    def test_attempt_is_create_only(self):
        attempt_id = "a-" + "d" * 32
        values = {
            "requested_url": "https://example.com/",
            "request_method": "GET",
            "attempted_at": "2026-12-13T12:00:00+00:00",
            "outcome": "failed",
            "reason": "Connection failed.",
            "attempt_id": attempt_id,
        }
        write_attempt(self.root, **values)
        with self.assertRaises(PayloadStoreError):
            write_attempt(self.root, **values)

    def test_attempt_requires_timezone_aware_timestamp(self):
        with self.assertRaises(ValueError):
            write_attempt(
                self.root,
                requested_url="https://example.com/",
                request_method="GET",
                attempted_at="2026-12-13T12:00:00",
                outcome="failed",
                reason="Connection failed.",
            )


if __name__ == "__main__":
    unittest.main()
