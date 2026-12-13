"""HTML-native, byte-exact payload storage.

This module uses only the Python standard library. It never executes HTML,
JavaScript, browser code, or content from a stored payload.
"""
from __future__ import annotations

import base64
import hashlib
import html
import os
import re
import secrets
from dataclasses import dataclass
from html.parser import HTMLParser
from pathlib import Path
from typing import Iterable

SCHEMA_VERSION = "0.2.0"
CHUNK_BYTES = 49_152
_ID_PATTERN = re.compile(r"^p-[0-9a-f]{32}$")
_HEX_SHA256 = re.compile(r"^[0-9a-f]{64}$")


class PayloadStoreError(Exception):
    """Raised when a payload cannot be safely written, read, or verified."""


@dataclass(frozen=True)
class PayloadReference:
    payload_id: str
    byte_length: int
    sha256: str
    chunk_count: int
    manifest_path: str


def allocate_payload_id(existing: Iterable[str] = ()) -> str:
    """Allocate a local random payload ID and reject collisions."""
    known = set(existing)
    for _ in range(32):
        candidate = "p-" + secrets.token_hex(16)
        if candidate not in known:
            return candidate
    raise PayloadStoreError("Unable to allocate a collision-free payload ID")


def _validate_payload_id(payload_id: str) -> None:
    if not _ID_PATTERN.fullmatch(payload_id):
        raise PayloadStoreError("Invalid payload ID")


def _document(title: str, article: str) -> str:
    return (
        "<!doctype html>\n<html lang=\"en\">\n<head>\n"
        "<meta charset=\"utf-8\">\n"
        f"<title>{html.escape(title)}</title>\n"
        "</head>\n<body>\n"
        f"{article}\n"
        "</body>\n</html>\n"
    )


def _chunk_document(payload_id: str, index: int, raw: bytes) -> str:
    encoded = base64.b64encode(raw).decode("ascii")
    article = (
        f'<article data-record-kind="payload-chunk" '
        f'data-schema-version="{SCHEMA_VERSION}" '
        f'data-payload-id="{payload_id}" '
        f'data-chunk-index="{index}" data-encoding="base64">\n'
        f'<pre data-field="chunk-data">{encoded}</pre>\n'
        "</article>"
    )
    return _document(f"Payload {payload_id} chunk {index}", article)


def _manifest_document(payload_id: str, raw: bytes, chunks: list[bytes]) -> str:
    digest = hashlib.sha256(raw).hexdigest()
    entries = []
    for index, chunk in enumerate(chunks):
        name = f"{index:08d}.html"
        entries.append(
            f'<li data-chunk-index="{index}" '
            f'data-decoded-byte-length="{len(chunk)}">'
            f'<a href="chunks/{name}">{name}</a></li>'
        )
    article = (
        f'<article data-record-kind="payload-manifest" '
        f'data-schema-version="{SCHEMA_VERSION}" '
        f'data-payload-id="{payload_id}">\n'
        f'<p data-field="payload-id">{payload_id}</p>\n'
        f'<p data-field="body-byte-length">{len(raw)}</p>\n'
        f'<p data-field="body-sha256">{digest}</p>\n'
        f'<p data-field="chunk-count">{len(chunks)}</p>\n'
        f'<ol data-field="chunks">{"".join(entries)}</ol>\n'
        "</article>"
    )
    return _document(f"Payload manifest {payload_id}", article)


def write_payload(root: str | Path, raw: bytes, payload_id: str | None = None) -> PayloadReference:
    """Write exact bytes as create-only Base64 HTML chunks and a manifest."""
    if not isinstance(raw, bytes):
        raise TypeError("raw payload must be bytes")
    root_path = Path(root)
    root_path.mkdir(parents=True, exist_ok=True)
    if payload_id is None:
        existing = (p.name for p in root_path.iterdir() if p.is_dir())
        payload_id = allocate_payload_id(existing)
    _validate_payload_id(payload_id)

    payload_dir = root_path / payload_id
    try:
        payload_dir.mkdir(exist_ok=False)
        chunks_dir = payload_dir / "chunks"
        chunks_dir.mkdir(exist_ok=False)
        chunks = [raw[i:i + CHUNK_BYTES] for i in range(0, len(raw), CHUNK_BYTES)]
        for index, chunk in enumerate(chunks):
            path = chunks_dir / f"{index:08d}.html"
            with path.open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(_chunk_document(payload_id, index, chunk))
        manifest_path = payload_dir / "manifest.html"
        with manifest_path.open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(_manifest_document(payload_id, raw, chunks))
    except FileExistsError as exc:
        raise PayloadStoreError(f"Payload identity or target already exists: {payload_id}") from exc
    except Exception:
        # Preserve a partial directory for explicit inspection; never silently
        # erase possible evidence after a failed write.
        raise

    return PayloadReference(
        payload_id=payload_id,
        byte_length=len(raw),
        sha256=hashlib.sha256(raw).hexdigest(),
        chunk_count=(len(raw) + CHUNK_BYTES - 1) // CHUNK_BYTES,
        manifest_path=str(Path(payload_id) / "manifest.html"),
    )


class _InertHTMLGuard(HTMLParser):
    """Reject active markup and remote-loading attributes in stored documents."""

    ACTIVE_TAGS = {
        "script", "iframe", "object", "embed", "form", "style", "link",
        "svg", "canvas", "video", "audio", "img", "source",
    }
    URL_ATTRIBUTES = {"src", "action", "formaction", "xlink:href"}

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.violations: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag.lower() in self.ACTIVE_TAGS:
            self.violations.append(f"active or externally loading element: {tag}")
        for name, value in attrs:
            lowered = name.lower()
            if lowered.startswith("on") or lowered == "style":
                self.violations.append(f"active attribute: {name}")
            if lowered in self.URL_ATTRIBUTES:
                self.violations.append(f"resource-loading attribute: {name}")
            if lowered in {"href", "src"} and value:
                target = value.strip().lower()
                if target.startswith(("javascript:", "vbscript:", "data:", "http:", "https:", "//")):
                    self.violations.append(f"executable or remote URL: {value}")


def _assert_inert_html(source: str) -> None:
    guard = _InertHTMLGuard()
    guard.feed(source)
    guard.close()
    if guard.violations:
        raise PayloadStoreError("; ".join(guard.violations))


class _ManifestParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self.fields: dict[str, list[str]] = {}
        self.chunks: list[tuple[int, int, str]] = []
        self._current_chunk: dict[str, object] | None = None
        self._in_chunks = False
        self._capture_field: str | None = None

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag == "article" and values.get("data-record-kind") == "payload-manifest":
            if self.root is not None:
                raise PayloadStoreError("Multiple payload manifest roots")
            self.root = values
        if tag == "ol" and values.get("data-field") == "chunks":
            self._in_chunks = True
        if tag == "li" and self._in_chunks:
            try:
                self._current_chunk = {
                    "index": int(values["data-chunk-index"]),
                    "length": int(values["data-decoded-byte-length"]),
                    "href": "",
                }
            except (KeyError, ValueError) as exc:
                raise PayloadStoreError("Malformed chunk manifest entry") from exc
        if tag == "a" and self._current_chunk is not None:
            self._current_chunk["href"] = values.get("href") or ""

        field = values.get("data-field")
        if field in {"payload-id", "body-byte-length", "body-sha256", "chunk-count"}:
            self._capture_field = field
            self.fields.setdefault(field, [])

    def handle_endtag(self, tag: str) -> None:
        if tag == "li" and self._current_chunk is not None:
            item = self._current_chunk
            self.chunks.append((int(item["index"]), int(item["length"]), str(item["href"])))
            self._current_chunk = None
        if tag == "ol" and self._in_chunks:
            self._in_chunks = False
        if tag in {"p"}:
            self._capture_field = None

    def handle_data(self, data: str) -> None:
        if self._capture_field is not None:
            self.fields[self._capture_field].append(data.strip())


class _ChunkParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self._in_pre = False
        self.data_parts: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag == "article" and values.get("data-record-kind") == "payload-chunk":
            if self.root is not None:
                raise PayloadStoreError("Multiple payload chunk roots")
            self.root = values
        if tag == "pre" and values.get("data-field") == "chunk-data":
            self._in_pre = True

    def handle_endtag(self, tag: str) -> None:
        if tag == "pre":
            self._in_pre = False

    def handle_data(self, data: str) -> None:
        if self._in_pre:
            self.data_parts.append(data)


def _single(fields: dict[str, list[str]], name: str) -> str:
    values = fields.get(name, [])
    if len(values) != 1:
        raise PayloadStoreError(f"Manifest field {name!r} must occur exactly once")
    return values[0]


def read_payload(root: str | Path, payload_id: str) -> bytes:
    """Reconstruct and verify one payload without executing any stored content."""
    _validate_payload_id(payload_id)
    payload_dir = Path(root) / payload_id
    manifest_source = (payload_dir / "manifest.html").read_text(encoding="utf-8")
    _assert_inert_html(manifest_source)
    manifest = _ManifestParser()
    manifest.feed(manifest_source)
    manifest.close()

    if manifest.root is None:
        raise PayloadStoreError("Payload manifest root is missing")
    if manifest.root.get("data-schema-version") != SCHEMA_VERSION:
        raise PayloadStoreError("Unsupported payload schema version")
    if manifest.root.get("data-payload-id") != payload_id:
        raise PayloadStoreError("Payload identity mismatch")

    fields = {key: values for key, values in manifest.fields.items()}
    if _single(fields, "payload-id") != payload_id:
        raise PayloadStoreError("Manifest payload identity mismatch")
    try:
        expected_length = int(_single(fields, "body-byte-length"))
        expected_count = int(_single(fields, "chunk-count"))
    except ValueError as exc:
        raise PayloadStoreError("Invalid manifest length or chunk count") from exc
    expected_digest = _single(fields, "body-sha256")
    if not _HEX_SHA256.fullmatch(expected_digest):
        raise PayloadStoreError("Invalid SHA-256 syntax")
    if expected_length < 0 or expected_count < 0:
        raise PayloadStoreError("Negative length or chunk count")
    required_count = (expected_length + CHUNK_BYTES - 1) // CHUNK_BYTES
    if expected_count != required_count:
        raise PayloadStoreError("Chunk count is inconsistent with total byte length")
    if len(manifest.chunks) != expected_count:
        raise PayloadStoreError("Chunk count does not match manifest")

    output = bytearray()
    for expected_index, (index, decoded_length, href) in enumerate(manifest.chunks):
        if index != expected_index:
            raise PayloadStoreError("Chunk indexes must be contiguous and zero-based")
        expected_href = f"chunks/{index:08d}.html"
        if href != expected_href:
            raise PayloadStoreError("Unexpected or non-canonical chunk path")
        chunk_path = payload_dir / expected_href
        chunk_source = chunk_path.read_text(encoding="utf-8")
        _assert_inert_html(chunk_source)
        chunk_parser = _ChunkParser()
        chunk_parser.feed(chunk_source)
        chunk_parser.close()
        root_attrs = chunk_parser.root
        if root_attrs is None:
            raise PayloadStoreError(f"Chunk {index} root is missing")
        if root_attrs.get("data-schema-version") != SCHEMA_VERSION:
            raise PayloadStoreError(f"Chunk {index} schema version mismatch")
        if root_attrs.get("data-payload-id") != payload_id:
            raise PayloadStoreError(f"Chunk {index} payload identity mismatch")
        if root_attrs.get("data-chunk-index") != str(index):
            raise PayloadStoreError(f"Chunk {index} identity mismatch")
        if root_attrs.get("data-encoding") != "base64":
            raise PayloadStoreError(f"Chunk {index} encoding mismatch")
        encoded = "".join(chunk_parser.data_parts)
        try:
            decoded = base64.b64decode(encoded, validate=True)
        except Exception as exc:
            raise PayloadStoreError(f"Chunk {index} contains invalid Base64") from exc
        if len(decoded) != decoded_length:
            raise PayloadStoreError(f"Chunk {index} decoded length mismatch")
        if len(decoded) == 0 or len(decoded) > CHUNK_BYTES:
            raise PayloadStoreError(f"Chunk {index} has an invalid decoded size")
        if expected_index < expected_count - 1 and len(decoded) != CHUNK_BYTES:
            raise PayloadStoreError(f"Non-final chunk {index} has the wrong size")
        output.extend(decoded)

    result = bytes(output)
    if len(result) != expected_length:
        raise PayloadStoreError("Reconstructed payload length mismatch")
    if hashlib.sha256(result).hexdigest() != expected_digest:
        raise PayloadStoreError("Reconstructed payload SHA-256 mismatch")
    return result
