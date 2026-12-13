"""Persistent HTML-only site and resource identity mappings."""
from __future__ import annotations

import hashlib
import ipaddress
import html
import re
import secrets
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

from .receipt_store import PayloadStoreError, SCHEMA_VERSION, _assert_inert_html


_ID_RE = re.compile(r"^(?:s|r)-[0-9a-f]{32}$")


class _IdentityParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root: dict[str, str] | None = None
        self.fields: dict[str, list[str]] = {}
        self._field: str | None = None

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag == "article" and values.get("data-record-kind") in {
            "site-identity", "resource-identity"
        }:
            if self.root is not None:
                raise PayloadStoreError("Multiple identity record roots")
            self.root = {key: value for key, value in values.items() if value is not None}
        field = values.get("data-field")
        if field in {"canonical-host", "canonical-url"}:
            self._field = field
            self.fields.setdefault(field, [])

    def handle_endtag(self, tag: str) -> None:
        if tag == "p":
            self._field = None

    def handle_data(self, data: str) -> None:
        if self._field is not None:
            self.fields[self._field].append(data.strip())


def _single(fields: dict[str, list[str]], name: str) -> str:
    values = fields.get(name, [])
    if len(values) != 1:
        raise PayloadStoreError(f"Identity field {name!r} must occur exactly once")
    return values[0]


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
    """Create-only HTML mappings from canonical locators to random local IDs.

    Site IDs are keyed by normalized hostname. Resource IDs are keyed by site ID
    plus normalized URL. IDs themselves are random and never derived from locators.
    """

    def __init__(self, root: str | Path) -> None:
        self.root = Path(root)
        self.sites = self.root / "identities" / "sites"
        self.resources = self.root / "identities" / "resources"
        self.sites.mkdir(parents=True, exist_ok=True)
        self.resources.mkdir(parents=True, exist_ok=True)

    def _id_exists(self, identity: str) -> bool:
        for path in self.root.glob("identities/**/*.html"):
            source = path.read_text(encoding="utf-8")
            parser = _IdentityParser()
            parser.feed(source)
            parser.close()
            if parser.root and parser.root.get("data-identity") == identity:
                return True
        return False

    def _allocate(self, prefix: str) -> str:
        for _ in range(32):
            candidate = prefix + secrets.token_hex(16)
            if not self._id_exists(candidate):
                return candidate
        raise PayloadStoreError("Unable to allocate a unique local identity")

    def _read_mapping(self, path: Path, record_kind: str) -> tuple[str, dict[str, str]]:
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
        if not _ID_RE.fullmatch(identity):
            raise PayloadStoreError(f"Invalid identity in {path}")
        return identity, parser.root

    def site_id_for_url(self, url: str) -> str:
        host = normalize_host(url)
        key = hashlib.sha256(host.encode("ascii")).hexdigest()
        path = self.sites / f"{key}.html"
        if path.exists():
            identity, _ = self._read_mapping(path, "site-identity")
            parser = _IdentityParser()
            parser.feed(path.read_text(encoding="utf-8"))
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
            '</article></body></html>'
        )
        try:
            with path.open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(document)
        except FileExistsError:
            return self.site_id_for_url(url)
        return identity

    def resource_id_for_url(self, url: str, site_id: str | None = None) -> str:
        canonical_url = normalize_resource_url(url)
        expected_site_id = self.site_id_for_url(url)
        if site_id is not None and site_id != expected_site_id:
            raise PayloadStoreError("Resource URL does not belong to the supplied site identity")
        site_id = expected_site_id
        key_material = site_id + "\0" + canonical_url
        key = hashlib.sha256(key_material.encode("utf-8")).hexdigest()
        path = self.resources / f"{key}.html"
        if path.exists():
            identity, root_attrs = self._read_mapping(path, "resource-identity")
            parser = _IdentityParser()
            parser.feed(path.read_text(encoding="utf-8"))
            if root_attrs.get("data-site-id") != site_id:
                raise PayloadStoreError("Resource site identity mismatch")
            if _single(parser.fields, "canonical-url") != canonical_url:
                raise PayloadStoreError("Resource locator index collision or tampering")
            return identity

        identity = self._allocate("r-")
        document = (
            '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            f'<title>Resource identity {identity}</title></head><body>'
            f'<article data-record-kind="resource-identity" data-schema-version="{SCHEMA_VERSION}" '
            f'data-identity="{identity}" data-site-id="{site_id}">'
            f'<p data-field="canonical-url">{html.escape(canonical_url)}</p>'
            '</article></body></html>'
        )
        try:
            with path.open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(document)
        except FileExistsError:
            return self.resource_id_for_url(url, site_id)
        return identity
