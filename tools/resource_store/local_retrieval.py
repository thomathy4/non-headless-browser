"""Offline retrieval and HTML navigation indexes for locally retained resources."""
from __future__ import annotations

import html
import re
from dataclasses import dataclass
from datetime import datetime, timezone
from html.parser import HTMLParser
from pathlib import Path

from .receipt_store import PayloadStoreError, SCHEMA_VERSION, _assert_inert_html, read_payload


_ID_PATTERNS = {
    "record-id": re.compile(r"^rc-[0-9a-f]{32}$"),
    "site-id": re.compile(r"^s-[0-9a-f]{32}$"),
    "resource-id": re.compile(r"^r-[0-9a-f]{32}$"),
    "payload-id": re.compile(r"^p-[0-9a-f]{32}$"),
}
_REQUIRED_FIELDS = {
    "record-id", "site-id", "resource-id", "locator-id", "requested-url", "response-request-url",
    "final-url", "request-method", "received-at", "response-status", "media-type",
    "body-byte-length", "body-sha256", "body-capture-boundary",
    "content-encoding-observation", "payload-id", "payload-location",
    "capture-scope", "capture-agent", "receipt-state",
}


class _ReceiptParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self.fields: dict[str, list[str]] = {}
        self.states: dict[str, str] = {}
        self.lists: dict[str, list[str]] = {}
        self.links: dict[str, str] = {}
        self._scalar: str | None = None
        self._list: str | None = None
        self._item: list[str] | None = None
        self._link_field: str | None = None

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag == "article" and values.get("data-record-kind") == "resource-receipt":
            if self.root is not None:
                raise PayloadStoreError("Multiple receipt roots")
            self.root = {key: value for key, value in values.items() if value is not None}
        if tag == "p" and values.get("data-field"):
            self._scalar = values["data-field"]
            self.fields.setdefault(self._scalar, [])
            self.states[self._scalar] = values.get("data-state", "observed")
        if tag == "ol" and values.get("data-field"):
            self._list = values["data-field"]
            self.lists.setdefault(self._list, [])
        if tag == "li" and self._list is not None:
            self._item = []
        if tag == "a" and self._scalar == "payload-location" and values.get("href"):
            self._link_field = self._scalar
            self.links[self._link_field] = values["href"]

    def handle_endtag(self, tag: str) -> None:
        if tag == "p":
            self._scalar = None
            self._link_field = None
        elif tag == "li" and self._list is not None and self._item is not None:
            self.lists[self._list].append("".join(self._item).strip())
            self._item = None
        elif tag == "ol":
            self._list = None
            self._item = None

    def handle_data(self, data: str) -> None:
        if self._scalar is not None:
            self.fields[self._scalar].append(data)
        if self._item is not None:
            self._item.append(data)


@dataclass(frozen=True)
class ReceiptRecord:
    receipt_id: str
    fields: dict[str, str]
    states: dict[str, str]
    lists: dict[str, list[str]]
    payload_link: str | None


@dataclass(frozen=True)
class RetrievedResource:
    receipt_id: str
    site_id: str
    resource_id: str
    locator_id: str
    requested_url: str
    response_request_url: str
    received_at: str
    media_type: str
    body: bytes
    body_sha256: str


def _one(parser: _ReceiptParser, field: str) -> str:
    values = parser.fields.get(field, [])
    if len(values) != 1:
        raise PayloadStoreError(f"Receipt field {field!r} must occur exactly once")
    return values[0].strip()


def read_receipt(root: str | Path, receipt_id: str, verify_payload: bool = True) -> ReceiptRecord:
    if not _ID_PATTERNS["record-id"].fullmatch(receipt_id):
        raise PayloadStoreError("Invalid receipt identity")
    path = Path(root) / "receipts" / f"{receipt_id}.html"
    source = path.read_text(encoding="utf-8")
    _assert_inert_html(source)
    parser = _ReceiptParser()
    parser.feed(source)
    parser.close()

    if parser.root is None:
        raise PayloadStoreError("Receipt root is missing")
    if parser.root.get("data-record-kind") != "resource-receipt":
        raise PayloadStoreError("Receipt record kind mismatch")
    if parser.root.get("data-schema-version") != SCHEMA_VERSION:
        raise PayloadStoreError("Receipt schema version mismatch")
    if parser.root.get("data-record-id") != receipt_id:
        raise PayloadStoreError("Receipt root identity mismatch")

    fields = {name: _one(parser, name) for name in _REQUIRED_FIELDS}
    if fields["record-id"] != receipt_id:
        raise PayloadStoreError("Receipt record-id does not match its path")
    for field in ("site-id", "resource-id"):
        if not _ID_PATTERNS[field].fullmatch(fields[field]):
            raise PayloadStoreError(f"Invalid {field}")
    if not re.fullmatch(r"l-[0-9a-f]{32}", fields["locator-id"]):
        raise PayloadStoreError("Invalid locator-id")
    if fields["receipt-state"] not in {"complete", "incomplete"}:
        raise PayloadStoreError("Invalid receipt state")
    if fields["receipt-state"] == "incomplete" and len(parser.fields.get("incomplete-reason", [])) != 1:
        raise PayloadStoreError("Incomplete receipts require one incomplete-reason field")
    try:
        received_at = datetime.fromisoformat(fields["received-at"].replace("Z", "+00:00"))
    except ValueError as exc:
        raise PayloadStoreError("Invalid receipt timestamp") from exc
    if received_at.tzinfo is None:
        raise PayloadStoreError("Receipt timestamp must include a timezone")
    try:
        status = int(fields["response-status"])
        byte_length = int(fields["body-byte-length"])
    except ValueError as exc:
        raise PayloadStoreError("Invalid response status or body length") from exc
    if not 100 <= status <= 599 or byte_length < 0:
        raise PayloadStoreError("Response status or body length is outside the valid range")
    if not re.fullmatch(r"[0-9a-f]{64}", fields["body-sha256"]):
        raise PayloadStoreError("Invalid body SHA-256")
    if "request-headers" not in parser.fields and "request-headers" not in parser.lists:
        raise PayloadStoreError("Receipt request-headers are missing")
    if "response-headers" not in parser.fields and "response-headers" not in parser.lists:
        raise PayloadStoreError("Receipt response-headers are missing")
    if not parser.lists.get("redirect-chain"):
        raise PayloadStoreError("Receipt redirect-chain is missing")
    chain = parser.lists["redirect-chain"]
    if chain[0] != fields["requested-url"]:
        raise PayloadStoreError("Redirect chain does not begin at requested-url")
    if chain[-1] != fields["response-request-url"] or fields["final-url"] != fields["response-request-url"]:
        raise PayloadStoreError("Redirect chain does not end at this response URL")

    prior_receipts = parser.lists.get("redirect-receipt-ids", [])
    if len(prior_receipts) != len(set(prior_receipts)) or any(not _ID_PATTERNS["record-id"].fullmatch(item) for item in prior_receipts):
        raise PayloadStoreError("Invalid redirect receipt identities")
    representations = parser.lists.get("derived-representation-ids", [])
    if len(representations) != len(set(representations)) or any(not re.fullmatch(r"v-[0-9a-f]{32}", item) for item in representations):
        raise PayloadStoreError("Invalid derived representation identities")
    if len(prior_receipts) != len(parser.lists["redirect-chain"]) - 1:
        raise PayloadStoreError("Redirect receipt count does not match the preceding redirect responses")
    for prior_id in prior_receipts:
        if not (Path(root) / "receipts" / f"{prior_id}.html").is_file():
            raise PayloadStoreError(f"Missing preceding redirect receipt: {prior_id}")
    from .identity_store import IdentityRegistry
    locator = IdentityRegistry(root).locator_for_url(fields["response-request-url"])
    if (
        locator["locator_id"] != fields["locator-id"]
        or locator["resource_id"] != fields["resource-id"]
        or locator["site_id"] != fields["site-id"]
    ):
        raise PayloadStoreError("Receipt locator identity does not match its site/resource association")

    payload_state = parser.states.get("payload-id", "observed")
    payload_id = fields["payload-id"]
    if payload_state == "observed":
        if not _ID_PATTERNS["payload-id"].fullmatch(payload_id):
            raise PayloadStoreError("Invalid payload identity")
        expected_link = f"../payloads/{payload_id}/manifest.html"
        if parser.links.get("payload-location") != expected_link:
            raise PayloadStoreError("Payload manifest link does not match payload identity")
        if verify_payload:
            body = read_payload(Path(root) / "payloads", payload_id)
            if len(body) != byte_length:
                raise PayloadStoreError("Receipt body length does not match retained payload")
            import hashlib
            if hashlib.sha256(body).hexdigest() != fields["body-sha256"]:
                raise PayloadStoreError("Receipt body digest does not match retained payload")
    elif payload_state == "not-retained":
        if fields["receipt-state"] == "complete":
            raise PayloadStoreError("A complete receipt cannot have an unretained payload")
    else:
        raise PayloadStoreError("Unsupported payload-id state")

    return ReceiptRecord(
        receipt_id=receipt_id,
        fields=fields,
        states=parser.states,
        lists=parser.lists,
        payload_link=parser.links.get("payload-location"),
    )


def retrieve_resource(
    root: str | Path,
    resource_id: str,
    receipt_id: str | None = None,
) -> RetrievedResource:
    """Reconstruct the retained response body using local files only."""
    if not _ID_PATTERNS["resource-id"].fullmatch(resource_id):
        raise PayloadStoreError("Invalid resource identity")
    receipt_dir = Path(root) / "receipts"
    records = []
    for path in receipt_dir.glob("rc-*.html"):
        candidate_id = path.stem
        record = read_receipt(root, candidate_id, verify_payload=False)
        if record.fields["resource-id"] == resource_id and (
            receipt_id is None or candidate_id == receipt_id
        ):
            records.append(record)
    if not records:
        raise FileNotFoundError(f"No local receipt found for resource {resource_id}")
    records.sort(
        key=lambda record: datetime.fromisoformat(record.fields["received-at"].replace("Z", "+00:00")).astimezone(timezone.utc),
        reverse=True,
    )
    record = records[0]
    if record.states.get("payload-id", "observed") != "observed":
        raise PayloadStoreError("Selected receipt has no retained payload")
    payload_id = record.fields["payload-id"]
    body = read_payload(Path(root) / "payloads", payload_id)
    if len(body) != int(record.fields["body-byte-length"]):
        raise PayloadStoreError("Retrieved body length does not match receipt")
    import hashlib
    digest = hashlib.sha256(body).hexdigest()
    if digest != record.fields["body-sha256"]:
        raise PayloadStoreError("Retrieved body digest does not match receipt")
    return RetrievedResource(
        receipt_id=record.receipt_id,
        site_id=record.fields["site-id"],
        resource_id=resource_id,
        locator_id=record.fields["locator-id"],
        requested_url=record.fields["requested-url"],
        response_request_url=record.fields["response-request-url"],
        received_at=record.fields["received-at"],
        media_type=record.fields["media-type"],
        body=body,
        body_sha256=digest,
    )


def rebuild_local_indexes(root: str | Path) -> list[Path]:
    """Rebuild mutable HTML site/resource indexes from receipts and locator records."""
    from .identity_store import IdentityRegistry

    root_path = Path(root)
    registry = IdentityRegistry(root_path)
    receipts_by_resource: dict[str, list[ReceiptRecord]] = {}
    sites: dict[str, dict[str, list[ReceiptRecord]]] = {}

    for path in (root_path / "receipts").glob("rc-*.html"):
        record = read_receipt(root_path, path.stem, verify_payload=True)
        resource_id = record.fields["resource-id"]
        site_id = record.fields["site-id"]
        receipts_by_resource.setdefault(resource_id, []).append(record)
        sites.setdefault(site_id, {}).setdefault(resource_id, []).append(record)

    locators_by_resource: dict[str, list[dict[str, str]]] = {}
    for resource_id in registry.list_resource_ids():
        locators = registry.list_locators(resource_id)
        locators_by_resource[resource_id] = locators
        for locator in locators:
            sites.setdefault(locator["site_id"], {}).setdefault(resource_id, [])

    written: list[Path] = []
    all_resource_ids = sorted(set(receipts_by_resource) | set(locators_by_resource))
    for resource_id in all_resource_ids:
        records = receipts_by_resource.get(resource_id, [])
        records.sort(
            key=lambda item: datetime.fromisoformat(item.fields["received-at"].replace("Z", "+00:00")).astimezone(timezone.utc),
            reverse=True,
        )
        locators = locators_by_resource.get(resource_id, [])
        directory = root_path / "resources" / resource_id
        directory.mkdir(parents=True, exist_ok=True)

        locator_rows = []
        for locator in locators:
            locator_filename = Path(locator["path"]).name
            locator_rows.append(
                '<li><a href="../../identities/locators/' + html.escape(locator_filename) +
                '">' + html.escape(locator["canonical_url"]) + '</a> — ' +
                html.escape(locator["relationship"]) + ' — ' +
                html.escape(locator["evidence"]) + '</li>'
            )

        receipt_rows = []
        for record in records:
            payload_id = record.fields["payload-id"]
            payload_state = record.states.get("payload-id", "observed")
            payload_link = (
                '<a href="../../payloads/' + html.escape(payload_id) +
                '/manifest.html">Original payload manifest</a>'
                if payload_state == "observed" else "<span>Payload not retained</span>"
            )
            representation_links = []
            for representation_id in record.lists.get("derived-representation-ids", []):
                representation_record = root_path / "representations" / representation_id / "record.html"
                if not representation_record.is_file():
                    raise PayloadStoreError(f"Missing derived representation record: {representation_id}")
                from .representation_store import read_representation
                read_representation(root_path, representation_id)
                representation_links.append(
                    '<a href="../../representations/' + html.escape(representation_id) +
                    '/record.html">Derived representation ' + html.escape(representation_id) + '</a>'
                )
            receipt_rows.append(
                '<li><a href="../../receipts/' + html.escape(record.receipt_id) +
                '.html">Receipt ' + html.escape(record.receipt_id) + '</a> '
                + payload_link + ' ' + ' '.join(representation_links) + ' '
                + html.escape(record.fields["received-at"]) + '</li>'
            )

        display_url = (
            records[0].fields["final-url"] if records
            else next((item["canonical_url"] for item in locators if item["relationship"] == "canonical"),
                      locators[0]["canonical_url"] if locators else "No locator recorded")
        )
        locator_section = (
            '<h2>Known locators</h2><ol>' + "".join(locator_rows) + '</ol>'
            if locator_rows else '<p>No locator records exist.</p>'
        )
        receipt_section = (
            '<h2>Receipt history</h2><ol>' + "".join(receipt_rows) + '</ol>'
            if receipt_rows else '<p>No response receipts have been recorded yet.</p>'
        )
        document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            f'<title>Local resource {resource_id}</title></head><body>'
            f'<main data-record-kind="local-resource-index" data-resource-id="{resource_id}">'
            f'<h1>Local resource {resource_id}</h1>'
            f'<p>{html.escape(display_url)}</p>'
            + locator_section + receipt_section +
            '</main></body></html>'
        )
        target = directory / "index.html"
        temp = directory / "index.html.tmp"
        temp.write_text(document, encoding="utf-8")
        temp.replace(target)
        written.append(target)

    for site_id, resource_groups in sites.items():
        directory = root_path / "sites" / site_id
        directory.mkdir(parents=True, exist_ok=True)
        rows = []
        for resource_id, records in sorted(resource_groups.items()):
            locators = [
                item for item in locators_by_resource.get(resource_id, [])
                if item["site_id"] == site_id
            ]
            if records:
                latest = max(
                    records,
                    key=lambda item: datetime.fromisoformat(item.fields["received-at"].replace("Z", "+00:00")).astimezone(timezone.utc),
                )
                display_url = latest.fields["final-url"]
            else:
                display_url = locators[0]["canonical_url"] if locators else resource_id
            rows.append(
                '<li><a href="../../resources/' + html.escape(resource_id) +
                '/index.html">' + html.escape(display_url) +
                '</a> — ' + html.escape(resource_id) + '</li>'
            )
        document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            f'<title>Local site {site_id}</title></head><body>'
            f'<main data-record-kind="local-site-index" data-site-id="{site_id}">'
            f'<h1>Local site {site_id}</h1><ol>' + "".join(rows) + '</ol>'
            '</main></body></html>'
        )
        target = directory / "index.html"
        temp = directory / "index.html.tmp"
        temp.write_text(document, encoding="utf-8")
        temp.replace(target)
        written.append(target)
    return written
