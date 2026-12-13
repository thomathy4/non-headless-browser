from __future__ import annotations

import argparse
import asyncio
import hashlib
import html
import ipaddress
import os
import platform
import socket
from dataclasses import asdict, dataclass
from importlib.metadata import version as package_version
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urljoin, urlsplit

from html.parser import HTMLParser

from tools.resource_store.identity_store import IdentityRegistry
from tools.resource_store.local_retrieval import rebuild_local_indexes
from tools.resource_store.receipt_store import read_payload, write_payload
from tools.resource_store.receipt_writer import write_attempt, write_receipt
from tools.resource_store.representation_store import allocate_representation_id, write_representation
from playwright.async_api import async_playwright


class FetchBlockedError(RuntimeError):
    """A navigation or resource was denied by the retrieval policy."""

    def __init__(self, message: str, response_events=None, blocked_resources=None):
        super().__init__(message)
        self.response_events = list(response_events or [])
        self.blocked_resources = list(blocked_resources or [])


@dataclass
class FetchResult:
    requested_url: str
    final_url: str
    status: int
    content_type: str
    media_type: str | None
    content_encoding_observation: str | None
    request_method: str
    request_headers: list[dict[str, str]]
    response_headers: list[dict[str, str]]
    capture_agent: str
    received_at: str
    redirect_chain: list[str]
    redirect_responses: list[dict[str, object]]
    blocked_resources: list[dict[str, str]]
    omissions: list[dict[str, str | None]]
    capture_scope: str
    body_sha256: str
    static_text_fragment_sha256: str
    static_text_document_sha256: str
    complete: bool
    mode: str
    javascript_enabled: bool
    rendered_title: str
    decoded_source_html: str
    static_text_html: str
    raw_body: bytes

    def report(self) -> dict:
        result = asdict(self)
        result["raw_body_byte_length"] = len(self.raw_body)
        result["body_capture_boundary"] = "playwright-response-body"
        result["http_success"] = 200 <= self.status < 300
        result["request_header_count"] = len(self.request_headers)
        result["response_header_count"] = len(self.response_headers)
        result["redirect_response_count"] = len(self.redirect_responses)
        result.pop("request_headers")
        result.pop("response_headers")
        result.pop("redirect_responses")
        result.pop("decoded_source_html")
        result.pop("static_text_html")
        result.pop("raw_body")
        return result


def _origin(url: str) -> tuple[str, str, int]:
    p = urlsplit(url)
    if p.scheme not in {"http", "https"} or not p.hostname:
        raise ValueError("Only absolute HTTP(S) URLs are permitted")
    if p.username is not None or p.password is not None:
        raise ValueError("URLs containing credentials are not permitted")
    host = p.hostname.encode("idna").decode("ascii").lower().rstrip(".")
    port = p.port or (443 if p.scheme == "https" else 80)
    return p.scheme.lower(), host, port


def _resolve_addresses(host: str) -> set[str]:
    try:
        answers = socket.getaddrinfo(host, None, type=socket.SOCK_STREAM)
    except OSError as exc:
        raise ValueError(f"DNS resolution failed for {host}: {exc}") from exc
    addresses = {answer[4][0].split("%", 1)[0] for answer in answers}
    if not addresses:
        raise ValueError(f"No DNS addresses returned for {host}")
    return addresses


def validate_target(
    url: str,
    expected_origin: tuple[str, str, int],
    *,
    private_test_hosts: frozenset[str] = frozenset(),
    resolver=_resolve_addresses,
) -> None:
    """Validate origin and resolved addresses before Chromium is allowed to request.

    private_test_hosts is an explicit test-only escape hatch for loopback fixtures.
    Production callers must leave it empty. A deployment still needs OS/container
    egress controls to close the DNS-check-to-connect race.
    """
    scheme, host, port = _origin(url)
    if (scheme, host, port) != expected_origin:
        raise ValueError("Cross-origin request or redirect blocked")
    if port not in ({80, 443} if host not in private_test_hosts else {port}):
        raise ValueError("Non-standard destination port blocked")
    if host in private_test_hosts:
        return
    if host == "localhost" or host.endswith((".localhost", ".local", ".internal", ".test", ".invalid", ".onion")):
        raise ValueError("Local or special-use hostname blocked")
    try:
        literal = ipaddress.ip_address(host)
    except ValueError:
        addresses = resolver(host)
    else:
        raise ValueError(f"Non-public or IP-literal destination blocked: {literal}")
    for value in addresses:
        address = ipaddress.ip_address(value)
        if not address.is_global:
            raise ValueError(f"Non-public destination address blocked: {address}")


_BLOCKED_CONTENT_TAGS = {
    "script", "style", "noscript", "iframe", "object", "embed",
    "svg", "canvas", "video", "audio", "form", "template", "applet", "frame", "frameset", "portal", "fencedframe",
}
_OMITTED_ELEMENTS = {"img", "source", "track", "link", "input", "button"}
_BLOCK_BOUNDARIES = {"address", "article", "blockquote", "br", "dd", "div", "dl",
                     "dt", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ol",
                     "p", "section", "table", "tr", "ul"}


class _StaticTextParser(HTMLParser):
    """Extract visible text only; never preserve markup or execute active content."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self.omissions: list[dict[str, str | None]] = []
        self.blocked_stack: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = dict(attrs)
        if tag in _BLOCKED_CONTENT_TAGS:
            feature = "external_script" if tag == "script" and values.get("src") else tag
            self.omissions.append({
                "feature": feature,
                "id": None,
                "source_url": values.get("src") if tag == "script" else None,
                "sha256": None,
                "reason": f"{tag} content omitted from the text-only representation",
            })
            self.blocked_stack.append(tag)
        elif tag in _OMITTED_ELEMENTS:
            self.omissions.append({
                "feature": tag,
                "id": None,
                "source_url": None,
                "sha256": None,
                "reason": f"{tag} element omitted from the text-only representation",
            })

        for name, _value in attrs:
            lowered = name.lower()
            if lowered.startswith("on"):
                self.omissions.append({
                    "feature": "event_handler",
                    "id": None,
                    "source_url": None,
                    "sha256": None,
                    "reason": f"{tag}[{name}] omitted; attribute value not retained",
                })
            elif lowered == "style":
                self.omissions.append({
                    "feature": "style_attribute",
                    "id": None,
                    "source_url": None,
                    "sha256": None,
                    "reason": f"{tag}[style] omitted from text-only output",
                })

        if tag == "meta" and str(values.get("http-equiv", "")).lower() == "refresh":
            self.omissions.append({
                "feature": "meta_refresh",
                "id": None,
                "source_url": None,
                "sha256": None,
                "reason": "automatic navigation metadata omitted",
            })

        if not self.blocked_stack and tag in _BLOCK_BOUNDARIES:
            self.parts.append("\n")

    def handle_startendtag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        # In HTML, a self-closing flag does not reliably close raw-text elements
        # such as script/style. Keep their content blocked until an explicit end tag.
        self.handle_starttag(tag, attrs)
        if tag not in _BLOCKED_CONTENT_TAGS:
            self.handle_endtag(tag)

    def handle_endtag(self, tag: str) -> None:
        for index in range(len(self.blocked_stack) - 1, -1, -1):
            if self.blocked_stack[index] == tag:
                del self.blocked_stack[index:]
                break
        if not self.blocked_stack and tag in _BLOCK_BOUNDARIES:
            self.parts.append("\n")

    def handle_data(self, data: str) -> None:
        if not self.blocked_stack:
            self.parts.append(data)


def make_static_text_representation(
    decoded_source_html: str,
    body_sha256: str,
    source_url: str,
) -> tuple[str, str, str, list[dict[str, str | None]]]:
    """Create a text-only HTML derivative using only Python's standard library.

    Source markup, attributes, scripts, styles, and embedded content are not
    copied into the derivative. The exact received body remains a separate input
    and must be retained independently by the byte-preserving payload store.
    """
    parser = _StaticTextParser()
    parser.feed(decoded_source_html)
    parser.close()
    visible_text = "".join(parser.parts)
    visible_text = "\n".join(line.strip() for line in visible_text.splitlines() if line.strip())
    fragment = f"<pre>{html.escape(visible_text)}</pre>"
    core_hash = hashlib.sha256(fragment.encode("utf-8")).hexdigest()

    omission_items = "".join(
        "<li>" + html.escape(
            f"{item['feature']} | {item['reason']} | source={item['source_url'] or 'not recorded'}"
        ) + "</li>"
        for item in parser.omissions
    )
    omission_manifest = (
        f"<details><summary>Omitted content and behavior ({len(parser.omissions)} records)</summary>"
        f"<ul>{omission_items}</ul></details>"
    )
    document = (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        '<meta name="robots" content="noindex,nofollow">'
        f'<meta name="browser:source-url" content="{html.escape(source_url, quote=True)}">'
        f'<meta name="browser:raw-sha256" content="{html.escape(body_sha256, quote=True)}">'
        f'<meta name="browser:static-text-sha256" content="{core_hash}">'
        '<title>Static text representation</title></head><body>'
        '<p><strong>Derived text-only representation.</strong> This is not the original response. '
        'Markup, active behavior, attributes, and embedded media are omitted.</p>'
        f'{omission_manifest}{fragment}</body></html>'
    )
    final_hash = hashlib.sha256(document.encode("utf-8")).hexdigest()
    return document, core_hash, final_hash, parser.omissions


async def fetch_static(
    url: str,
    *,
    timeout_ms: int = 20000,
    private_test_hosts: frozenset[str] = frozenset(),
    _test_responses: dict[str, dict] | None = None,
) -> FetchResult:
    """Fetch one HTML document in Chromium with page JavaScript disabled.

    Only requests to the exact starting origin are permitted. Every redirect and
    subresource is checked independently. Other origins are recorded as blocked.
    """
    expected_origin = _origin(url)
    # Validate the first destination before starting Chromium.
    validate_target(url, expected_origin, private_test_hosts=private_test_hosts)
    blocked: list[dict[str, str]] = []
    redirects: list[str] = []
    redirect_responses: list[dict[str, object]] = []

    async with async_playwright() as playwright:
        browser = await playwright.chromium.launch(
            headless=True,
            executable_path=os.getenv("CHROMIUM_EXECUTABLE") or None,
            args=[
                "--disable-background-networking",
                "--disable-component-update",
                "--disable-sync",
                "--no-first-run",
                "--no-default-browser-check",
            ],
        )
        try:
            context = await browser.new_context(
                java_script_enabled=False,
                service_workers="block",
                accept_downloads=False,
                ignore_https_errors=False,
            )
            page = await context.new_page()

            validated_final_url = url
            redirects = [url]

            async def guard(route):
                nonlocal validated_final_url, redirects
                request = route.request
                request_url = request.url
                try:
                    validate_target(
                        request_url,
                        expected_origin,
                        private_test_hosts=private_test_hosts,
                    )
                    if request.method not in {"GET", "HEAD"}:
                        raise ValueError("State-changing request method blocked")
                    if not request.is_navigation_request or request.frame != page.main_frame:
                        path = urlsplit(request_url).path.lower()
                        if path.endswith("/favicon.ico"):
                            await route.abort("blockedbyclient")
                            return
                        raise ValueError("Subresource not captured by the main-document-only prototype")

                    # Deterministic fixture responses are used only by tests.
                    # They bypass network I/O while still exercising Chromium's
                    # navigation and the same route policy for all other requests.
                    fixture = (_test_responses or {}).get(request_url)
                    if fixture is not None:
                        await route.fulfill(
                            status=fixture["status"],
                            headers=fixture.get("headers", {}),
                            body=fixture.get("body", ""),
                        )
                        return

                    # Playwright's ordinary page-route handler sees only the first
                    # request in a redirect chain. Fetch each response without
                    # automatic redirects, validate Location, then request the
                    # next hop ourselves. This prevents the destination from
                    # receiving a request before policy validation.
                    current_url = request_url
                    chain = [current_url]
                    current_response = await route.fetch(max_redirects=0)
                    redirect_statuses = {301, 302, 303, 307, 308}
                    for redirect_count in range(5):
                        location = current_response.headers.get("location")
                        if current_response.status not in redirect_statuses or not location:
                            break
                        redirect_body = await current_response.body()
                        redirect_headers = current_response.headers_array
                        redirect_media_values = [
                            item["value"] for item in redirect_headers
                            if item["name"].lower() == "content-type"
                        ]
                        redirect_encoding_values = [
                            item["value"] for item in redirect_headers
                            if item["name"].lower() == "content-encoding"
                        ]
                        redirect_responses.append({
                            "url": current_url,
                            "status": current_response.status,
                            "headers": redirect_headers,
                            "body": redirect_body,
                            "request_method": request.method,
                            "request_headers": await request.headers_array() if redirect_count == 0 else None,
                            "received_at": datetime.now(timezone.utc).isoformat(),
                            "redirect_chain": list(chain),
                            "body_capture_boundary": "playwright-api-response-body",
                            "media_type": (
                                redirect_media_values[0].split(";", 1)[0].strip().lower()
                                if redirect_media_values else None
                            ),
                            "content_encoding_observation": (
                                ", ".join(redirect_encoding_values) if redirect_encoding_values else None
                            ),
                            "capture_agent": (
                                f"headless-chromium-validation/0.1; Python {platform.python_version()}; "
                                f"Playwright {package_version('playwright')}; Chromium {browser.version}"
                            ),
                        })
                        target_url = urljoin(current_url, location)
                        validate_target(
                            target_url,
                            expected_origin,
                            private_test_hosts=private_test_hosts,
                        )
                        current_url = target_url
                        chain.append(current_url)
                        current_response = await route.fetch(
                            url=current_url,
                            max_redirects=0,
                        )
                    else:
                        raise ValueError("Redirect limit exceeded")

                    if (
                        current_response.status in redirect_statuses
                        and current_response.headers.get("location")
                    ):
                        raise ValueError("Redirect limit exceeded")

                    validated_final_url = current_url
                    redirects = chain
                    await route.fulfill(response=current_response)
                    return
                except ValueError as exc:
                    blocked.append({"url": request_url, "reason": str(exc)})
                    await route.abort("blockedbyclient")
                except Exception:
                    # Preserve network/TLS failures as failures; do not turn them
                    # into a successful or incomplete receipt.
                    raise

            await page.route("**/*", guard)
            try:
                response = await page.goto(
                    url, wait_until="domcontentloaded", timeout=timeout_ms
                )
            except Exception as exc:
                if blocked:
                    raise FetchBlockedError(
                        f"Navigation stopped by policy; blocked {len(blocked)} request(s)",
                        response_events=redirect_responses,
                        blocked_resources=blocked,
                    ) from exc
                raise
            try:
                await page.wait_for_load_state("networkidle", timeout=1500)
            except Exception:
                pass
            if response is None:
                raise FetchBlockedError("Chromium returned no main-document response")
            final_url = validated_final_url
            if _origin(final_url) != expected_origin:
                raise FetchBlockedError("Final URL escaped the requested origin")
            body = await response.body()
            content_type = response.headers.get("content-type", "")
            if "text/html" not in content_type.lower():
                raise FetchBlockedError(f"Expected text/html, received {content_type!r}")
            request_headers = await response.request.headers_array()
            response_headers = await response.headers_array()
            media_type = content_type.split(";", 1)[0].strip().lower() or None
            content_encodings = [
                header["value"] for header in response_headers
                if header["name"].lower() == "content-encoding"
            ]
            content_encoding = ", ".join(content_encodings) if content_encodings else None
            capture_agent = (
                f"headless-chromium-validation/0.1; Python {platform.python_version()}; "
                f"Playwright {package_version('playwright')}; Chromium {browser.version}"
            )
            body_hash = hashlib.sha256(body).hexdigest()
            decoded_source_html = body.decode("utf-8", errors="replace")
            static_text, fragment_hash, document_hash, omissions = make_static_text_representation(decoded_source_html, body_hash, final_url)
            status = response.status
            return FetchResult(
                requested_url=url,
                final_url=final_url,
                status=status,
                content_type=content_type,
                media_type=media_type,
                content_encoding_observation=content_encoding,
                request_method=response.request.method,
                request_headers=request_headers,
                response_headers=response_headers,
                capture_agent=capture_agent,
                received_at=datetime.now(timezone.utc).isoformat(),
                redirect_chain=redirects,
                redirect_responses=redirect_responses,
                blocked_resources=blocked,
                omissions=omissions,
                capture_scope="main_document_only",
                body_sha256=body_hash,
                static_text_fragment_sha256=fragment_hash,
                static_text_document_sha256=document_hash,
                complete=True,
                mode="static_only",
                javascript_enabled=False,
                rendered_title=await page.title(),
                decoded_source_html=decoded_source_html,
                static_text_html=static_text,
                raw_body=body,
            )
        finally:
            await browser.close()


def _persist_redirect_response(output: Path, registry: IdentityRegistry, requested_url: str,
                                event: dict, prior_receipt_ids: list[str]) -> tuple[str, object]:
    body = event["body"]
    payload_reference = write_payload(output / "payloads", body)
    reconstructed = read_payload(output / "payloads", payload_reference.payload_id)
    if reconstructed != body:
        raise RuntimeError("Redirect response payload failed byte-for-byte verification")

    response_url = str(event["url"])
    site_id = registry.site_id_for_url(response_url)
    resource_id = registry.resource_id_for_url(response_url, site_id)
    locator = registry.locator_for_url(response_url)
    receipt_reference = write_receipt(
        output,
        site_id=site_id,
        resource_id=resource_id,
        locator_id=locator["locator_id"],
        requested_url=requested_url,
        response_request_url=response_url,
        final_url=response_url,
        redirect_chain=event["redirect_chain"],
        request_method=event["request_method"],
        request_headers=event["request_headers"],
        received_at=event["received_at"],
        response_status=event["status"],
        response_headers=event["headers"],
        media_type=event["media_type"],
        body=body,
        body_capture_boundary=event["body_capture_boundary"],
        content_encoding_observation=event["content_encoding_observation"],
        payload_reference=payload_reference,
        capture_scope="redirect_response_only",
        capture_agent=event["capture_agent"],
        receipt_state="complete",
        redirect_receipt_ids=prior_receipt_ids,
    )
    return receipt_reference.receipt_id, payload_reference


def _blocked_report(attempt_reference, redirect_receipt_ids: list[str], reason: str) -> str:
    links = "".join(
        f'<li><a href="receipts/{receipt_id}.html">Redirect receipt {html.escape(receipt_id)}</a></li>'
        for receipt_id in redirect_receipt_ids
    )
    return (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        '<title>Blocked navigation record</title></head><body><main>'
        '<h1>Navigation blocked</h1>'
        f'<p>{html.escape(reason)}</p>'
        f'<p><a href="attempts/{attempt_reference.attempt_id}.html">Open request-attempt record</a></p>'
        f'<ol>{links}</ol></main></body></html>'
    )


def _report_html(report: dict, payload_reference, receipt_reference, representation_reference, locator: dict[str, str], site_id: str, resource_id: str,
                 redirect_receipt_ids: list[str]) -> str:
    rows = []
    locator_filename = Path(locator["path"]).name
    values = dict(report)
    values["site_id"] = site_id
    values["resource_id"] = resource_id
    values["locator_id"] = locator["locator_id"]
    values["locator_record"] = "identities/locators/" + locator_filename
    values["receipt_id"] = receipt_reference.receipt_id
    values["receipt_path"] = receipt_reference.path
    values["redirect_receipt_ids"] = redirect_receipt_ids
    values["local_site_index"] = f"sites/{site_id}/index.html"
    values["local_resource_index"] = f"resources/{resource_id}/index.html"
    values["representation_id"] = representation_reference.representation_id
    values["representation_document"] = representation_reference.document_path
    values["representation_record"] = representation_reference.record_path
    values["representation_sha256"] = representation_reference.document_sha256
    values["payload_id"] = payload_reference.payload_id
    values["payload_manifest"] = payload_reference.manifest_path
    values["payload_chunk_count"] = payload_reference.chunk_count
    values["payload_sha256"] = payload_reference.sha256
    for key, value in sorted(values.items()):
        rows.append(
            "<dt>" + html.escape(str(key)) + "</dt><dd><pre>"
            + html.escape(str(value)) + "</pre></dd>"
        )
    redirect_links = "".join(
        f'<li><a href="receipts/{html.escape(receipt_id)}.html">Redirect response receipt {html.escape(receipt_id)}</a></li>'
        for receipt_id in redirect_receipt_ids
    )
    return (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        '<title>Capture diagnostic report</title></head><body>'
        '<main><h1>Capture diagnostic report</h1>'
        '<p>This is a diagnostic HTML report. The canonical request/response facts are in the linked receipts.</p>'
        '<p>The exact response-body bytes are stored separately in Base64 HTML payload chunks.</p>'
        f'<p><a href="receipts/{receipt_reference.receipt_id}.html">Open final response receipt</a></p>'
        f'<p><a href="sites/{site_id}/index.html">Open canonical local site</a></p>'
        f'<p><a href="resources/{resource_id}/index.html">Open local resource history</a></p>'
        f'<p><a href="identities/locators/{html.escape(locator_filename)}">Open locator association record</a></p>'
        f'<p><a href="representations/{representation_reference.representation_id}/document.html">Open text-only derived representation</a></p>'
        f'<p><a href="representations/{representation_reference.representation_id}/record.html">Open representation provenance record</a></p>'
        f'<ol>{redirect_links}</ol>'
        '<dl>' + "".join(rows) + '</dl></main></body></html>'
    )


async def _main() -> None:
    parser = argparse.ArgumentParser(description="Fetch a static HTML representation with Chromium")
    parser.add_argument("url")
    parser.add_argument("--out", default="artifacts/example-com")
    args = parser.parse_args()
    output = Path(args.out)
    output.mkdir(parents=True, exist_ok=True)

    try:
        result = await fetch_static(args.url)
    except FetchBlockedError as exc:
        registry = IdentityRegistry(output)
        redirect_receipt_ids = []
        for event in exc.response_events:
            receipt_id, _payload = _persist_redirect_response(
                output, registry, args.url, event, redirect_receipt_ids
            )
            redirect_receipt_ids.append(receipt_id)
        attempt_reference = write_attempt(
            output,
            requested_url=args.url,
            request_method="GET",
            attempted_at=datetime.now(timezone.utc).isoformat(),
            outcome="blocked",
            reason=str(exc),
            redirect_receipt_ids=redirect_receipt_ids,
            blocked_resources=exc.blocked_resources,
        )
        (output / "blocked-navigation.html").write_text(
            _blocked_report(attempt_reference, redirect_receipt_ids, str(exc)),
            encoding="utf-8",
        )
        rebuild_local_indexes(output)
        print(f"Navigation blocked; attempt_id={attempt_reference.attempt_id}")
        raise SystemExit(2)
    except Exception as exc:
        attempt_reference = write_attempt(
            output,
            requested_url=args.url,
            request_method="GET",
            attempted_at=datetime.now(timezone.utc).isoformat(),
            outcome="failed",
            reason=f"{type(exc).__name__}: {exc}",
        )
        print(f"Capture failed; attempt_id={attempt_reference.attempt_id}")
        raise SystemExit(1)

    payload_reference = write_payload(output / "payloads", result.raw_body)
    reconstructed = read_payload(output / "payloads", payload_reference.payload_id)
    if reconstructed != result.raw_body:
        raise RuntimeError("Stored payload failed byte-for-byte verification")

    identity_registry = IdentityRegistry(output)
    redirect_receipt_ids = []
    for event in result.redirect_responses:
        receipt_id, _payload = _persist_redirect_response(
            output, identity_registry, result.requested_url, event, redirect_receipt_ids
        )
        redirect_receipt_ids.append(receipt_id)

    site_id = identity_registry.site_id_for_url(result.final_url)
    resource_id = identity_registry.resource_id_for_url(result.final_url, site_id)
    locator = identity_registry.locator_for_url(result.final_url)
    representation_id = allocate_representation_id(output)
    receipt_reference = write_receipt(
        output,
        site_id=site_id,
        resource_id=resource_id,
        locator_id=locator["locator_id"],
        requested_url=result.requested_url,
        response_request_url=result.final_url,
        final_url=result.final_url,
        redirect_chain=result.redirect_chain,
        request_method=result.request_method,
        request_headers=result.request_headers,
        received_at=result.received_at,
        response_status=result.status,
        response_headers=result.response_headers,
        media_type=result.media_type,
        body=result.raw_body,
        body_capture_boundary="playwright-response-body",
        content_encoding_observation=result.content_encoding_observation,
        payload_reference=payload_reference,
        capture_scope=result.capture_scope,
        capture_agent=result.capture_agent,
        receipt_state="complete",
        redirect_receipt_ids=redirect_receipt_ids,
        derived_representation_ids=[representation_id],
    )
    representation_reference = write_representation(
        output,
        representation_id=representation_id,
        source_receipt_id=receipt_reference.receipt_id,
        source_body_sha256=result.body_sha256,
        derived_at=datetime.now(timezone.utc).isoformat(),
        derivation_method="python-stdlib-htmlparser-visible-text-v1",
        representation_kind="text-only",
        html_document=result.static_text_html,
    )
    rebuild_local_indexes(output)
    (output / "report.html").write_text(
        _report_html(result.report(), payload_reference, receipt_reference, representation_reference,
                     locator, site_id, resource_id, redirect_receipt_ids),
        encoding="utf-8",
    )
    print(
        "Capture complete: "
        f"status={result.status}; "
        f"body_bytes={len(result.raw_body)}; "
        f"sha256={result.body_sha256}; "
        f"redirect_receipts={len(redirect_receipt_ids)}; "
        f"site_id={site_id}; "
        f"resource_id={resource_id}; "
        f"receipt_id={receipt_reference.receipt_id}; "
        f"payload_id={payload_reference.payload_id}"
    )


if __name__ == "__main__":
    asyncio.run(_main())
