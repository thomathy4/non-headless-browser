from __future__ import annotations

import hashlib
import tempfile
import unittest
from pathlib import Path

from tools.resource_store.receipt_store import (
    CHUNK_BYTES,
    PayloadStoreError,
    read_payload,
    write_payload,
)


class PayloadStoreTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def round_trip(self, raw: bytes):
        reference = write_payload(self.root, raw, "p-" + "1" * 32)
        self.assertEqual(reference.byte_length, len(raw))
        self.assertEqual(reference.sha256, hashlib.sha256(raw).hexdigest())
        self.assertEqual(read_payload(self.root, reference.payload_id), raw)
        return reference

    def test_empty_payload(self):
        reference = self.round_trip(b"")
        self.assertEqual(reference.chunk_count, 0)

    def test_arbitrary_bytes_and_invalid_utf8(self):
        raw = bytes(range(256)) * 401 + b"\x00\xff\xfe"
        reference = self.round_trip(raw)
        self.assertEqual(reference.chunk_count, (len(raw) + CHUNK_BYTES - 1) // CHUNK_BYTES)

    def test_exact_chunk_boundary(self):
        raw = bytes(range(256)) * (CHUNK_BYTES // 256)
        reference = self.round_trip(raw)
        self.assertEqual(reference.chunk_count, 1)

    def test_multiple_chunks_and_short_final_chunk(self):
        raw = b"\xff" * (CHUNK_BYTES * 2 + 17)
        reference = self.round_trip(raw)
        self.assertEqual(reference.chunk_count, 3)

    def test_existing_payload_identity_is_never_overwritten(self):
        self.round_trip(b"original")
        with self.assertRaises(PayloadStoreError):
            write_payload(self.root, b"replacement", "p-" + "1" * 32)
        self.assertEqual(read_payload(self.root, "p-" + "1" * 32), b"original")

    def test_modified_chunk_is_detected(self):
        reference = self.round_trip(b"A" * (CHUNK_BYTES + 1))
        chunk = self.root / reference.payload_id / "chunks" / "00000000.html"
        source = chunk.read_text(encoding="utf-8")
        chunk.write_text(source.replace("QUFB", "QUFC", 1), encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            read_payload(self.root, reference.payload_id)

    def test_missing_chunk_is_detected(self):
        reference = self.round_trip(b"B" * (CHUNK_BYTES + 1))
        chunk = self.root / reference.payload_id / "chunks" / "00000001.html"
        chunk.unlink()
        with self.assertRaises(FileNotFoundError):
            read_payload(self.root, reference.payload_id)

    def test_invalid_payload_identity_is_rejected(self):
        with self.assertRaises(PayloadStoreError):
            read_payload(self.root, "../not-a-payload")

    def test_active_markup_in_chunk_is_rejected(self):
        reference = self.round_trip(b"Z" * 10)
        chunk = self.root / reference.payload_id / "chunks" / "00000000.html"
        source = chunk.read_text(encoding="utf-8")
        source = source.replace("</article>", "<script>bad()</script></article>")
        chunk.write_text(source, encoding="utf-8")
        with self.assertRaises(PayloadStoreError):
            read_payload(self.root, reference.payload_id)


if __name__ == "__main__":
    unittest.main()
