"""Canonical HTML resource receipt writer."""
from __future__ import annotations

import hashlib
import html
import re
import secrets
from datetime import datetime
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Mapping

from .receipt_store import PayloadReference, PayloadStoreError, SCHEMA_VERSION


_RECEIPT_ID_RE = re.compile(r"^rc-[0-9a-f]{32}$")
_SITE_ID_RE = re.compile(r"^s-[0-9a-f]{32}$")
_RESOURCE_ID_RE = re.compile(r"^r-[0-9a-f]{32}$")
_ATTEMPT_ID_RE = re.compile(r"^a-[0-9a-f]{32}$")
_REPRESENTATION_ID_RE = re.compile(r"^v-[0-9a-f]{32}$")
_LOCATOR_ID_RE = re.compile(r"^l-[0-9a-f]{32}$")
_SENSITIVE_HEADER_MARKERS = ("authorization", "cookie", "api-key", "token", "secret", "password")


@dataclass(frozen=True)
class ReceiptReference:
    receipt_id: str
    path: str


def _allocate_receipt_id(existing: Iterable[str] = ()) -> str:
    known = set(existing)
    for _ in range(32):
        candidate = "rc-" + secrets.token_hex(16)
        if candidate not in known:
            return candidate
    raise PayloadStoreError("Unable to allocate a unique receipt identity")


def _scalar(name: str, value: str, state: str = "observed") -> str:
    return (
        f'<p data-field="{name}" data-state="{state}">'
        f'{html.escape(value)}</p>'
    )


def _ordered_list(name: str, values: Iterable[str]) -> str:
    entries = "".join(f"<li>{html.escape(value)}</li>" for value in values)
    return f'<ol data-field="{name}">{entries}</ol>'


def _headers_list(name: str, headers: Iterable[Mapping[str, str]] | None) -> str:
    if headers is None:
        return _scalar(name, "Header collection was not exposed by the capture interface.", "unknown")
    entries = []
    for header in headers:
        header_name = str(header.get("name", ""))
        value = str(header.get("value", ""))
        if not header_name:
            raise PayloadStoreError(f"Header entry in {name} has no name")
        if any(marker in header_name.lower() for marker in _SENSITIVE_HEADER_MARKERS):
            entries.append(
                f'<li data-state="redacted" data-header-name="{html.escape(header_name, quote=True)}">'
                "[redacted]</li>"
            )
        else:
            entries.append(
                f'<li data-state="observed" data-header-name="{html.escape(header_name, quote=True)}">'
                f'{html.escape(value)}</li>'
            )
    if not entries:
        return _scalar(name, "No header entries were exposed.", "unknown")
    return f'<ol data-field="{name}">{"".join(entries)}</ol>'


def write_receipt(
    root: str | Path,
    *,
    site_id: str,
    resource_id: str,
    locator_id: str,
    requested_url: str,
    response_request_url: str,
    final_url: str,
    redirect_chain: Iterable[str],
    request_method: str,
    request_headers: Iterable[Mapping[str, str]] | None,
    received_at: str,
    response_status: int,
    response_headers: Iterable[Mapping[str, str]] | None,
    media_type: str | None,
    body: bytes,
    body_capture_boundary: str,
    content_encoding_observation: str | None,
    payload_reference: PayloadReference | None,
    capture_scope: str,
    capture_agent: str,
    receipt_state: str = "complete",
    incomplete_reason: str | None = None,
    receipt_id: str | None = None,
    redirect_receipt_ids: Iterable[str] = (),
    derived_representation_ids: Iterable[str] = (),
) -> ReceiptReference:
    """Write one append-only HTML receipt for one response actually received."""
    if not isinstance(body, bytes):
        raise TypeError("receipt body must be bytes")
    if not _SITE_ID_RE.fullmatch(site_id) or not _RESOURCE_ID_RE.fullmatch(resource_id):
        raise PayloadStoreError("Invalid site or resource identity")
    if not _LOCATOR_ID_RE.fullmatch(locator_id):
        raise PayloadStoreError("Invalid locator identity")
    if not 100 <= int(response_status) <= 599:
        raise ValueError("response_status must be an HTTP status code")
    if not request_method or not requested_url or not final_url or not body_capture_boundary or not capture_scope or not capture_agent:
        raise ValueError("required receipt facts must not be empty")
    try:
        parsed_received_at = datetime.fromisoformat(received_at.replace("Z", "+00:00"))
    except ValueError as exc:
        raise ValueError("received_at must be an ISO 8601 timestamp") from exc
    if parsed_received_at.tzinfo is None:
        raise ValueError("received_at must include a timezone")
    if receipt_state not in {"complete", "incomplete"}:
        raise ValueError("receipt_state must be complete or incomplete")
    if receipt_state == "incomplete" and not incomplete_reason:
        raise ValueError("incomplete receipts require an explicit reason")

    body_length = len(body)
    body_digest = hashlib.sha256(body).hexdigest()
    if payload_reference is not None:
        if payload_reference.byte_length != body_length or payload_reference.sha256 != body_digest:
            raise PayloadStoreError("Payload reference does not match the response body")
        payload_value = _scalar("payload-id", payload_reference.payload_id)
        payload_link = (
            f'<p data-field="payload-location"><a href="../payloads/'
            f'{payload_reference.payload_id}/manifest.html">HTML payload manifest</a></p>'
        )
    else:
        payload_value = _scalar("payload-id", "Response body was not retained.", "not-retained")
        payload_link = _scalar("payload-location", "No local payload manifest exists.", "not-retained")
        if receipt_state == "complete":
            raise ValueError("A complete receipt requires a retained payload")

    receipt_dir = Path(root) / "receipts"
    receipt_dir.mkdir(parents=True, exist_ok=True)
    if receipt_id is None:
        receipt_id = _allocate_receipt_id(path.stem for path in receipt_dir.glob("rc-*.html"))
    if not _RECEIPT_ID_RE.fullmatch(receipt_id):
        raise PayloadStoreError("Invalid receipt identity")

    redirect_values = list(redirect_chain)
    if not redirect_values:
        raise ValueError("redirect_chain must contain at least the requested URL")
    if redirect_values[0] != requested_url or redirect_values[-1] != response_request_url or final_url != response_request_url:
        raise ValueError("redirect_chain must end at response_request_url, which must equal final_url")
    prior_receipts = list(redirect_receipt_ids)
    if len(prior_receipts) != len(set(prior_receipts)) or any(not _RECEIPT_ID_RE.fullmatch(item) for item in prior_receipts):
        raise ValueError("redirect_receipt_ids must be unique valid receipt identities")
    if len(prior_receipts) != len(redirect_values) - 1:
        raise ValueError("one prior redirect receipt is required for each preceding redirect response")
    representations = list(derived_representation_ids)
    if len(representations) != len(set(representations)) or any(not _REPRESENTATION_ID_RE.fullmatch(item) for item in representations):
        raise ValueError("derived_representation_ids must be unique valid representation identities")

    media_value = media_type or "Media type was not exposed by the capture interface."
    media_state = "observed" if media_type else "unknown"
    encoding_value = content_encoding_observation or "No Content-Encoding header was reported."
    encoding_state = "observed" if content_encoding_observation else "unknown"

    fields = [
        _scalar("record-id", receipt_id),
        _scalar("site-id", site_id),
        _scalar("resource-id", resource_id),
        _scalar("locator-id", locator_id),
        _scalar("requested-url", requested_url),
        _scalar("response-request-url", response_request_url),
        _scalar("final-url", final_url),
        _ordered_list("redirect-chain", redirect_values),
        *([_ordered_list("redirect-receipt-ids", prior_receipts)] if prior_receipts else []),
        *([_ordered_list("derived-representation-ids", representations)] if representations else []),
        _scalar("request-method", request_method),
        _headers_list("request-headers", request_headers),
        _scalar("received-at", received_at),
        _scalar("response-status", str(response_status)),
        _headers_list("response-headers", response_headers),
        _scalar("media-type", media_value, media_state),
        _scalar("body-byte-length", str(body_length)),
        _scalar("body-sha256", body_digest),
        _scalar("body-capture-boundary", body_capture_boundary),
        _scalar("content-encoding-observation", encoding_value, encoding_state),
        payload_value,
        payload_link,
        _scalar("capture-scope", capture_scope),
        _scalar("capture-agent", capture_agent),
        _scalar("receipt-state", receipt_state),
    ]
    if incomplete_reason:
        fields.append(_scalar("incomplete-reason", incomplete_reason))

    document = (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        f'<title>Resource receipt {receipt_id}</title></head><body>'
        f'<article data-record-kind="resource-receipt" '
        f'data-schema-version="{SCHEMA_VERSION}" data-record-id="{receipt_id}">'
        + "".join(fields)
        + '</article></body></html>'
    )

    path = receipt_dir / f"{receipt_id}.html"
    try:
        with path.open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(document)
    except FileExistsError as exc:
        raise PayloadStoreError(f"Receipt already exists and cannot be overwritten: {receipt_id}") from exc

    return ReceiptReference(receipt_id=receipt_id, path=str(path))


@dataclass(frozen=True)
class AttemptReference:
    attempt_id: str
    path: str


def write_attempt(
    root: str | Path,
    *,
    requested_url: str,
    request_method: str,
    attempted_at: str,
    outcome: str,
    reason: str,
    redirect_receipt_ids: Iterable[str] = (),
    blocked_resources: Iterable[Mapping[str, str]] = (),
    attempt_id: str | None = None,
) -> AttemptReference:
    """Write an HTML attempt record when a request does not reach a final response."""
    if not requested_url or not request_method or not reason:
        raise ValueError("attempt URL, method, and reason are required")
    if outcome not in {"blocked", "failed", "incomplete"}:
        raise ValueError("unsupported attempt outcome")
    try:
        parsed = datetime.fromisoformat(attempted_at.replace("Z", "+00:00"))
    except ValueError as exc:
        raise ValueError("attempted_at must be ISO 8601") from exc
    if parsed.tzinfo is None:
        raise ValueError("attempted_at must include a timezone")

    related = list(redirect_receipt_ids)
    if len(related) != len(set(related)) or any(not _RECEIPT_ID_RE.fullmatch(item) for item in related):
        raise ValueError("redirect_receipt_ids must be unique valid receipt identities")
    if attempt_id is None:
        attempt_id = "a-" + secrets.token_hex(16)
    if not _ATTEMPT_ID_RE.fullmatch(attempt_id):
        raise PayloadStoreError("Invalid attempt identity")

    redirect_list = _ordered_list("redirect-receipt-ids", related) if related else ""
    blocked_items = []
    for item in blocked_resources:
        url = str(item.get("url", ""))
        block_reason = str(item.get("reason", ""))
        blocked_items.append(
            "<li><span data-field=\"blocked-url\">" + html.escape(url) +
            "</span><span data-field=\"blocked-reason\">" + html.escape(block_reason) +
            "</span></li>"
        )
    blocked_list = (
        '<ol data-field="blocked-resources">' + "".join(blocked_items) + "</ol>"
        if blocked_items else _scalar("blocked-resources", "No additional blocked resources were recorded.", "unknown")
    )

    document = (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        f'<title>Request attempt {attempt_id}</title></head><body>'
        f'<article data-record-kind="request-attempt" data-schema-version="{SCHEMA_VERSION}" '
        f'data-attempt-id="{attempt_id}">'
        + _scalar("attempt-id", attempt_id)
        + _scalar("requested-url", requested_url)
        + _scalar("request-method", request_method)
        + _scalar("attempted-at", attempted_at)
        + _scalar("attempt-outcome", outcome)
        + _scalar("attempt-reason", reason)
        + redirect_list
        + blocked_list
        + '</article></body></html>'
    )
    attempts_dir = Path(root) / "attempts"
    attempts_dir.mkdir(parents=True, exist_ok=True)
    path = attempts_dir / f"{attempt_id}.html"
    try:
        with path.open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(document)
    except FileExistsError as exc:
        raise PayloadStoreError(f"Attempt already exists and cannot be overwritten: {attempt_id}") from exc
    return AttemptReference(attempt_id=attempt_id, path=str(path))
