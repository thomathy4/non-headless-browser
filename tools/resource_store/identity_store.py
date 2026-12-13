"""Persistent HTML-only logical identities and independent locator records."""
from __future__ import annotations

import hashlib
import html
import ipaddress
import re
import secrets
from datetime import datetime, timezone
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

from .receipt_store import PayloadStoreError, SCHEMA_VERSION, _assert_inert_html


_SITE_ID_RE = re.compile(r"^s-[0-9a-f]{32}$")
_RESOURCE_ID_RE = re.compile(r"^r-[0-9a-f]{32}$")
_LOCATOR_ID_RE = re.compile(r"^l-[0-9a-f]{32}$")


class _IdentityParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self.fields: dict[str, list[str]] = {}
        self._field: str | None = None

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag == "article" and values.get("data-record-kind") in {
            "site-identity", "resource-identity", "resource-locator"
        }:
            if self.root is not None:
                raise PayloadStoreError("Multiple identity record roots")
            self.root = {key: value for key, value in values.items() if value is not None}
        field = values.get("data-field")
        if field:
            self._field = field
            self.fields.setdefault(field, [])

    def handle_endtag(self, tag: str) -> None:
        if tag == "p":
            self._field = None

    def handle_data(self, data: str) -> None:
        if self._field is not None:
            self.fields[self._field].append(data)


def _single(fields: dict[str, list[str]], name: str) -> str:
    values = fields.get(name, [])
    if not values:
        raise PayloadStoreError(f"Identity field {name!r} must occur exactly once")
    return "".join(values).strip()


def _canonical_hostname(hostname: str) -> str:
    try:
        return ipaddress.ip_address(hostname).compressed
    except ValueError:
        return hostname.encode("idna").decode("ascii").lower().rstrip(".")


def normalize_host(url: str) -> str:
    parsed = urlsplit(url)
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.hostname:
        raise ValueError("Only absolute HTTP(S) URLs with a hostname have site identities")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("URLs containing credentials are not permitted")
    return _canonical_hostname(parsed.hostname)


def normalize_resource_url(url: str) -> str:
    parsed = urlsplit(url)
    scheme = parsed.scheme.lower()
    if scheme not in {"http", "https"} or not parsed.hostname:
        raise ValueError("Only absolute HTTP(S) resource URLs are supported")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("URLs containing credentials are not permitted")
    host = _canonical_hostname(parsed.hostname)
    port = parsed.port
    default_port = 443 if scheme == "https" else 80
    host_authority = f"[{host}]" if ":" in host else host
    authority = host_authority if port is None or port == default_port else f"{host_authority}:{port}"
    path = parsed.path or "/"
    # Fragments are client-side positions, not part of the server resource locator.
    return urlunsplit((scheme, authority, path, parsed.query, ""))


class IdentityRegistry:
    """Separate random logical identities from URL locator/alias records.

    A resource ID is allocated independently of any URL. Its first observed URL
    is recorded as a canonical locator. Additional or changed URLs are associated
    explicitly through alias records and never silently change the resource ID.
    """

    def __init__(self, root: str | Path) -> None:
        self.root = Path(root)
        self.identities = self.root / "identities"
        self.sites = self.identities / "sites"
        self.resources = self.identities / "resources"
        self.locators = self.identities / "locators"
        for directory in (self.sites, self.resources, self.locators):
            directory.mkdir(parents=True, exist_ok=True)

    def _id_exists(self, identity: str) -> bool:
        for path in self.identities.glob("**/*.html"):
            source = path.read_text(encoding="utf-8")
            parser = _IdentityParser()
            parser.feed(source)
            parser.close()
            if parser.root and identity in {
                parser.root.get("data-identity"),
                parser.root.get("data-locator-id"),
            }:
                return True
        return False

    def _allocate(self, prefix: str) -> str:
        for _ in range(32):
            candidate = prefix + secrets.token_hex(16)
            if not self._id_exists(candidate):
                return candidate
        raise PayloadStoreError("Unable to allocate a unique local identity")

    def _read_identity(self, path: Path, record_kind: str, pattern: re.Pattern[str]) -> tuple[str, dict[str, str], _IdentityParser]:
        source = path.read_text(encoding="utf-8")
        _assert_inert_html(source)
        parser = _IdentityParser()
        parser.feed(source)
        parser.close()
        if parser.root is None:
            raise PayloadStoreError(f"Identity record missing: {path}")
        if parser.root.get("data-record-kind") != record_kind:
            raise PayloadStoreError(f"Identity record kind mismatch: {path}")
        if parser.root.get("data-schema-version") != SCHEMA_VERSION:
            raise PayloadStoreError(f"Identity schema version mismatch: {path}")
        identity = parser.root.get("data-identity", "")
        if not pattern.fullmatch(identity):
            raise PayloadStoreError(f"Invalid identity in {path}")
        return identity, parser.root, parser

    def site_id_for_url(self, url: str) -> str:
        host = normalize_host(url)
        key = hashlib.sha256(host.encode("ascii")).hexdigest()
        path = self.sites / f"{key}.html"
        if path.exists():
            identity, _attrs, parser = self._read_identity(path, "site-identity", _SITE_ID_RE)
            if _single(parser.fields, "canonical-host") != host:
                raise PayloadStoreError("Site locator index collision or tampering")
            return identity

        identity = self._allocate("s-")
        document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            f'<title>Site identity {identity}</title></head><body>'
            f'<article data-record-kind="site-identity" data-schema-version="{SCHEMA_VERSION}" '
            f'data-identity="{identity}">'
            f'<p data-field="canonical-host">{html.escape(host)}</p>'
            f'<p data-field="created-at">{datetime.now(timezone.utc).isoformat()}</p>'
            '</article></body></html>'
        )
        try:
            with path.open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(document)
        except FileExistsError:
            return self.site_id_for_url(url)
        return identity

    def create_resource(self) -> str:
        """Allocate a logical resource identity without requiring a remote URL."""
        identity = self._allocate("r-")
        path = self.resources / f"{identity}.html"
        document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            f'<title>Resource identity {identity}</title></head><body>'
            f'<article data-record-kind="resource-identity" data-schema-version="{SCHEMA_VERSION}" '
            f'data-identity="{identity}">'
            f'<p data-field="created-at">{datetime.now(timezone.utc).isoformat()}</p>'
            '<p data-field="resource-state">active</p>'
            '</article></body></html>'
        )
        try:
            with path.open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(document)
        except FileExistsError:
            return self.create_resource()
        return identity

    def _locator_path(self, canonical_url: str) -> Path:
        key = hashlib.sha256(canonical_url.encode("utf-8")).hexdigest()
        return self.locators / f"{key}.html"

    def _read_locator(self, path: Path, expected_url: str | None = None) -> dict[str, str]:
        source = path.read_text(encoding="utf-8")
        _assert_inert_html(source)
        parser = _IdentityParser()
        parser.feed(source)
        parser.close()
        root = parser.root
        if root is None or root.get("data-record-kind") != "resource-locator":
            raise PayloadStoreError(f"Resource locator record missing or invalid: {path}")
        if root.get("data-schema-version") != SCHEMA_VERSION:
            raise PayloadStoreError("Resource locator schema version mismatch")
        locator_id = root.get("data-locator-id", "")
        resource_id = root.get("data-resource-id", "")
        site_id = root.get("data-site-id", "")
        if not _LOCATOR_ID_RE.fullmatch(locator_id):
            raise PayloadStoreError("Invalid locator identity")
        if not _RESOURCE_ID_RE.fullmatch(resource_id):
            raise PayloadStoreError("Invalid resource identity in locator")
        if not _SITE_ID_RE.fullmatch(site_id):
            raise PayloadStoreError("Invalid site identity in locator")
        canonical_url = _single(parser.fields, "canonical-url")
        if normalize_resource_url(canonical_url) != canonical_url:
            raise PayloadStoreError("Resource locator is not canonically normalized")
        if path.name != self._locator_path(canonical_url).name:
            raise PayloadStoreError("Resource locator is stored at the wrong canonical path")
        if expected_url is not None and canonical_url != expected_url:
            raise PayloadStoreError("Resource locator index collision or tampering")
        relationship = _single(parser.fields, "relationship")
        if relationship not in {"canonical", "alias"} or root.get("data-relationship") != relationship:
            raise PayloadStoreError("Invalid resource locator relationship")
        evidence = _single(parser.fields, "evidence")
        associated_at = _single(parser.fields, "associated-at")
        try:
            associated = datetime.fromisoformat(associated_at.replace("Z", "+00:00"))
        except ValueError as exc:
            raise PayloadStoreError("Invalid locator association timestamp") from exc
        if associated.tzinfo is None:
            raise PayloadStoreError("Locator association timestamp must include a timezone")
        expected_site = self.site_id_for_url(canonical_url)
        if expected_site != site_id:
            raise PayloadStoreError("Locator site identity does not match its hostname")
        self.read_resource_identity(resource_id)
        return {
            "locator_id": locator_id,
            "resource_id": resource_id,
            "site_id": site_id,
            "canonical_url": canonical_url,
            "relationship": relationship,
            "evidence": evidence,
            "associated_at": associated_at,
            "path": str(path),
        }

    def read_resource_identity(self, resource_id: str) -> dict[str, str]:
        if not _RESOURCE_ID_RE.fullmatch(resource_id):
            raise PayloadStoreError("Invalid resource identity")
        path = self.resources / f"{resource_id}.html"
        identity, _attrs, parser = self._read_identity(path, "resource-identity", _RESOURCE_ID_RE)
        if identity != resource_id:
            raise PayloadStoreError("Resource identity path mismatch")
        created_at = _single(parser.fields, "created-at")
        state = _single(parser.fields, "resource-state")
        if state != "active":
            raise PayloadStoreError("Unsupported resource identity state")
        return {"resource_id": identity, "created_at": created_at, "resource_state": state, "path": str(path)}

    def associate_locator(
        self,
        url: str,
        resource_id: str,
        *,
        relationship: str = "alias",
        evidence: str,
    ) -> str:
        """Associate a new URL with an existing logical resource identity."""
        if not _RESOURCE_ID_RE.fullmatch(resource_id):
            raise PayloadStoreError("Invalid resource identity")
        self.read_resource_identity(resource_id)
        if relationship not in {"canonical", "alias"}:
            raise ValueError("relationship must be canonical or alias")
        if not evidence.strip():
            raise ValueError("locator association requires explicit evidence")
        canonical_url = normalize_resource_url(url)
        site_id = self.site_id_for_url(canonical_url)
        path = self._locator_path(canonical_url)
        if path.exists():
            existing = self._read_locator(path, canonical_url)
            if existing["resource_id"] != resource_id:
                raise PayloadStoreError("This locator is already associated with another resource identity")
            return existing["locator_id"]

        if relationship == "canonical":
            existing_canonical = [
                item for item in self.list_locators(resource_id)
                if item["relationship"] == "canonical" and item["canonical_url"] != canonical_url
            ]
            if existing_canonical:
                raise PayloadStoreError("A resource identity may have only one canonical locator")

        locator_id = self._allocate("l-")
        associated_at = datetime.now(timezone.utc).isoformat()
        document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            f'<title>Resource locator {locator_id}</title></head><body>'
            f'<article data-record-kind="resource-locator" data-schema-version="{SCHEMA_VERSION}" '
            f'data-locator-id="{locator_id}" data-resource-id="{resource_id}" '
            f'data-site-id="{site_id}" data-relationship="{relationship}">'
            f'<p data-field="canonical-url">{html.escape(canonical_url)}</p>'
            f'<p data-field="relationship">{relationship}</p>'
            f'<p data-field="evidence">{html.escape(evidence)}</p>'
            f'<p data-field="associated-at">{associated_at}</p>'
            '</article></body></html>'
        )
        try:
            with path.open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(document)
        except FileExistsError:
            existing = self._read_locator(path, canonical_url)
            if existing["resource_id"] != resource_id:
                raise PayloadStoreError("Concurrent locator association conflict")
            return existing["locator_id"]
        return locator_id

    def locator_for_url(self, url: str) -> dict[str, str]:
        """Resolve the immutable locator association record for an observed URL."""
        canonical_url = normalize_resource_url(url)
        path = self._locator_path(canonical_url)
        if not path.exists():
            raise FileNotFoundError(f"No local locator association exists for {canonical_url}")
        return self._read_locator(path, canonical_url)

    def resource_id_for_url(self, url: str, site_id: str | None = None) -> str:
        """Resolve a URL locator, allocating a new logical identity if it is unknown."""
        canonical_url = normalize_resource_url(url)
        expected_site_id = self.site_id_for_url(url)
        if site_id is not None and site_id != expected_site_id:
            raise PayloadStoreError("Resource URL does not belong to the supplied site identity")
        path = self._locator_path(canonical_url)
        if path.exists():
            locator = self._read_locator(path, canonical_url)
            if locator["site_id"] != expected_site_id:
                raise PayloadStoreError("Resource locator is associated with the wrong site")
            return locator["resource_id"]

        resource_id = self.create_resource()
        self.associate_locator(
            canonical_url,
            resource_id,
            relationship="canonical",
            evidence="First observed locator for this local resource identity.",
        )
        return resource_id

    def list_locators(self, resource_id: str) -> list[dict[str, str]]:
        if not _RESOURCE_ID_RE.fullmatch(resource_id):
            raise PayloadStoreError("Invalid resource identity")
        self.read_resource_identity(resource_id)
        records = []
        for path in self.locators.glob("*.html"):
            record = self._read_locator(path)
            if record["resource_id"] == resource_id:
                records.append(record)
        records.sort(key=lambda item: item["associated_at"])
        return records


    def list_resource_ids(self) -> list[str]:
        """List logical resource identities, including identities without receipts."""
        identities = []
        for path in self.resources.glob("r-*.html"):
            resource_id = path.stem
            self.read_resource_identity(resource_id)
            identities.append(resource_id)
        return sorted(identities)
