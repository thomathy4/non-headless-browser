"""Immutable HTML records for derived resource representations."""
from __future__ import annotations

import hashlib
import html
import re
import secrets
from dataclasses import dataclass
from datetime import datetime
from html.parser import HTMLParser
from pathlib import Path

from .local_retrieval import read_receipt
from .receipt_store import PayloadStoreError, SCHEMA_VERSION, _assert_inert_html


_REPRESENTATION_ID_RE = re.compile(r"^v-[0-9a-f]{32}$")


@dataclass(frozen=True)
class RepresentationReference:
    representation_id: str
    document_path: str
    record_path: str
    document_sha256: str
    byte_length: int


def allocate_representation_id(root: str | Path) -> str:
    directory = Path(root) / "representations"
    directory.mkdir(parents=True, exist_ok=True)
    for _ in range(32):
        candidate = "v-" + secrets.token_hex(16)
        if not (directory / candidate).exists():
            return candidate
    raise PayloadStoreError("Unable to allocate a unique representation identity")


def write_representation(
    root: str | Path,
    *,
    representation_id: str,
    source_receipt_id: str,
    source_body_sha256: str,
    derived_at: str,
    derivation_method: str,
    representation_kind: str,
    html_document: str,
) -> RepresentationReference:
    """Write a create-only text-only HTML representation and its HTML record."""
    if not _REPRESENTATION_ID_RE.fullmatch(representation_id):
        raise PayloadStoreError("Invalid representation identity")
    if not re.fullmatch(r"[0-9a-f]{64}", source_body_sha256):
        raise PayloadStoreError("Invalid source body SHA-256")
    if not derivation_method or not representation_kind:
        raise ValueError("representation kind and derivation method are required")
    try:
        parsed = datetime.fromisoformat(derived_at.replace("Z", "+00:00"))
    except ValueError as exc:
        raise ValueError("derived_at must be ISO 8601") from exc
    if parsed.tzinfo is None:
        raise ValueError("derived_at must include a timezone")

    source_receipt = read_receipt(root, source_receipt_id, verify_payload=True)
    if source_receipt.fields["body-sha256"] != source_body_sha256:
        raise PayloadStoreError("Representation source digest does not match its receipt")
    if source_receipt.fields["receipt-state"] != "complete":
        raise PayloadStoreError("Only complete receipts can be representation sources")
    if representation_id not in source_receipt.lists.get("derived-representation-ids", []):
        raise PayloadStoreError("Source receipt does not declare this representation identity")

    if '<html lang="en">' not in html_document or "</head>" not in html_document:
        raise PayloadStoreError("Representation input is not the expected generated HTML document")
    content_digest = hashlib.sha256(html_document.encode("utf-8")).hexdigest()
    metadata = (
        f' data-record-kind="derived-representation" data-schema-version="{SCHEMA_VERSION}"'
        f' data-representation-id="{representation_id}"'
        f' data-source-receipt-id="{source_receipt_id}"'
    )
    document = html_document.replace('<html lang="en">', f'<html lang="en"{metadata}>', 1)
    meta = (
        f'<meta name="browser:representation-id" content="{representation_id}">'
        f'<meta name="browser:source-receipt-id" content="{source_receipt_id}">'
        f'<meta name="browser:source-body-sha256" content="{source_body_sha256}">'
        f'<meta name="browser:representation-content-sha256" content="{content_digest}">'
        f'<meta name="browser:derived-at" content="{html.escape(derived_at, quote=True)}">'
        f'<meta name="browser:derivation-method" content="{html.escape(derivation_method, quote=True)}">'
        f'<meta name="browser:representation-kind" content="{html.escape(representation_kind, quote=True)}">'
    )
    document = document.replace("</head>", meta + "</head>", 1)
    _assert_inert_html(document)
    document_bytes = document.encode("utf-8")
    document_digest = hashlib.sha256(document_bytes).hexdigest()

    document_dir = Path(root) / "representations" / representation_id
    document_dir.parent.mkdir(parents=True, exist_ok=True)
    try:
        document_dir.mkdir(parents=True, exist_ok=False)
    except FileExistsError as exc:
        raise PayloadStoreError(f"Representation already exists and cannot be overwritten: {representation_id}") from exc

    record = (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        f'<title>Representation record {representation_id}</title></head><body>'
        f'<article data-record-kind="representation-record" data-schema-version="{SCHEMA_VERSION}" '
        f'data-representation-id="{representation_id}" data-source-receipt-id="{source_receipt_id}">'
        f'<p data-field="representation-id">{representation_id}</p>'
        f'<p data-field="source-receipt-id">{source_receipt_id}</p>'
        f'<p data-field="representation-kind">{html.escape(representation_kind)}</p>'
        f'<p data-field="derivation-method">{html.escape(derivation_method)}</p>'
        f'<p data-field="derived-at">{html.escape(derived_at)}</p>'
        f'<p data-field="source-body-sha256">{source_body_sha256}</p>'
        f'<p data-field="representation-content-sha256">{content_digest}</p>'
        f'<p data-field="representation-document-sha256">{document_digest}</p>'
        f'<p data-field="representation-byte-length">{len(document_bytes)}</p>'
        '<p data-field="representation-location"><a href="document.html">Open derived HTML representation</a></p>'
        '</article></body></html>'
    )
    _assert_inert_html(record)
    try:
        with (document_dir / "document.html").open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(document)
        with (document_dir / "record.html").open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(record)
    except Exception:
        # Keep partial output visible for diagnosis; never overwrite it on retry.
        raise

    read_representation(root, representation_id)
    return RepresentationReference(
        representation_id=representation_id,
        document_path=str(document_dir / "document.html"),
        record_path=str(document_dir / "record.html"),
        document_sha256=document_digest,
        byte_length=len(document_bytes),
    )


class _RepresentationRecordParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self.fields: dict[str, list[str]] = {}
        self.links: dict[str, str] = {}
        self._field: str | None = None

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag == "article" and values.get("data-record-kind") == "representation-record":
            self.root = {key: value for key, value in values.items() if value is not None}
        if tag == "p" and values.get("data-field"):
            self._field = values["data-field"]
            self.fields.setdefault(self._field, [])
        if tag == "a" and self._field == "representation-location" and values.get("href"):
            self.links[self._field] = values["href"]

    def handle_endtag(self, tag: str) -> None:
        if tag == "p":
            self._field = None

    def handle_data(self, data: str) -> None:
        if self._field is not None:
            self.fields[self._field].append(data)


class _RepresentationDocumentParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self.meta: dict[str, str] = {}

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = {key: value for key, value in attrs if value is not None}
        if tag == "html":
            self.root = values
        elif tag == "meta" and values.get("name", "").startswith("browser:"):
            self.meta[values["name"]] = values.get("content", "")


@dataclass(frozen=True)
class RepresentationRecord:
    representation_id: str
    source_receipt_id: str
    fields: dict[str, str]
    document_path: str


def read_representation(root: str | Path, representation_id: str) -> RepresentationRecord:
    if not _REPRESENTATION_ID_RE.fullmatch(representation_id):
        raise PayloadStoreError("Invalid representation identity")
    directory = Path(root) / "representations" / representation_id
    record_path = directory / "record.html"
    document_path = directory / "document.html"
    record_source = record_path.read_text(encoding="utf-8")
    document = document_path.read_text(encoding="utf-8")
    _assert_inert_html(record_source)
    _assert_inert_html(document)

    parser = _RepresentationRecordParser()
    parser.feed(record_source)
    parser.close()
    if parser.root is None:
        raise PayloadStoreError("Representation record root is missing")
    if parser.root.get("data-schema-version") != SCHEMA_VERSION:
        raise PayloadStoreError("Representation record schema version mismatch")
    if parser.root.get("data-representation-id") != representation_id:
        raise PayloadStoreError("Representation record identity mismatch")

    required = {
        "representation-id", "source-receipt-id", "representation-kind",
        "derivation-method", "derived-at", "source-body-sha256",
        "representation-content-sha256", "representation-document-sha256",
        "representation-byte-length", "representation-location",
    }
    fields = {}
    for name in required:
        values = parser.fields.get(name, [])
        if len(values) != 1:
            raise PayloadStoreError(f"Representation field {name!r} must occur exactly once")
        fields[name] = values[0].strip()
    if fields["representation-id"] != representation_id:
        raise PayloadStoreError("Representation record field identity mismatch")
    if parser.links.get("representation-location") != "document.html":
        raise PayloadStoreError("Representation document link is invalid")

    try:
        derived_at = datetime.fromisoformat(fields["derived-at"].replace("Z", "+00:00"))
        byte_length = int(fields["representation-byte-length"])
    except ValueError as exc:
        raise PayloadStoreError("Invalid representation timestamp or byte length") from exc
    if derived_at.tzinfo is None or byte_length < 0:
        raise PayloadStoreError("Representation timestamp must be zoned and byte length nonnegative")

    document_bytes = document.encode("utf-8")
    digest = hashlib.sha256(document_bytes).hexdigest()
    if len(document_bytes) != byte_length or digest != fields["representation-document-sha256"]:
        raise PayloadStoreError("Representation document length or digest mismatch")

    document_parser = _RepresentationDocumentParser()
    document_parser.feed(document)
    document_parser.close()
    if document_parser.root is None:
        raise PayloadStoreError("Representation document root is missing")
    if document_parser.root.get("data-record-kind") != "derived-representation":
        raise PayloadStoreError("Representation document kind mismatch")
    if document_parser.root.get("data-schema-version") != SCHEMA_VERSION:
        raise PayloadStoreError("Representation document schema version mismatch")
    if document_parser.root.get("data-representation-id") != representation_id:
        raise PayloadStoreError("Representation document identity mismatch")
    if document_parser.root.get("data-source-receipt-id") != fields["source-receipt-id"]:
        raise PayloadStoreError("Representation source receipt mismatch")
    if not re.fullmatch(r"[0-9a-f]{64}", fields["source-body-sha256"]):
        raise PayloadStoreError("Invalid representation source digest")
    if not re.fullmatch(r"[0-9a-f]{64}", fields["representation-content-sha256"]):
        raise PayloadStoreError("Invalid representation content digest")
    expected_meta = {
        "browser:representation-id": representation_id,
        "browser:source-receipt-id": fields["source-receipt-id"],
        "browser:source-body-sha256": fields["source-body-sha256"],
        "browser:representation-content-sha256": fields["representation-content-sha256"],
        "browser:derived-at": fields["derived-at"],
        "browser:derivation-method": fields["derivation-method"],
        "browser:representation-kind": fields["representation-kind"],
    }
    for name, value in expected_meta.items():
        if document_parser.meta.get(name) != value:
            raise PayloadStoreError(f"Representation metadata mismatch: {name}")

    root_metadata = (
        f' data-record-kind="derived-representation" data-schema-version="{SCHEMA_VERSION}"'
        f' data-representation-id="{representation_id}"'
        f' data-source-receipt-id="{fields["source-receipt-id"]}"'
    )
    if root_metadata not in document:
        raise PayloadStoreError("Representation root provenance attributes are missing")
    base_document = document.replace(root_metadata, "", 1)
    for name, value in expected_meta.items():
        meta_tag = f'<meta name="{name}" content="{html.escape(value, quote=True)}">'
        if meta_tag not in base_document:
            raise PayloadStoreError(f"Representation metadata tag missing: {name}")
        base_document = base_document.replace(meta_tag, "", 1)
    base_digest = hashlib.sha256(base_document.encode("utf-8")).hexdigest()
    if base_digest != fields["representation-content-sha256"]:
        raise PayloadStoreError("Representation content digest mismatch")

    source_receipt = read_receipt(root, fields["source-receipt-id"], verify_payload=True)
    if source_receipt.fields["body-sha256"] != fields["source-body-sha256"]:
        raise PayloadStoreError("Representation source digest does not match receipt")
    if representation_id not in source_receipt.lists.get("derived-representation-ids", []):
        raise PayloadStoreError("Source receipt does not link this representation")

    return RepresentationRecord(
        representation_id=representation_id,
        source_receipt_id=fields["source-receipt-id"],
        fields=fields,
        document_path=str(document_path),
    )
