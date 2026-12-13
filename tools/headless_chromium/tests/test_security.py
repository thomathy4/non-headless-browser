import asyncio
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest
from headless_chromium.fetcher import make_static_text_representation

from headless_chromium.fetcher import (
    FetchBlockedError,
    _origin,
    fetch_static,
    validate_target,
)


def test_loopback_literal_is_rejected():
    origin = ("http", "127.0.0.1", 80)
    with pytest.raises(ValueError, match="Non-public"):
        validate_target("http://127.0.0.1/", origin)


def test_public_ip_literal_is_rejected():
    origin = ("https", "93.184.216.34", 443)
    with pytest.raises(ValueError, match="IP-literal"):
        validate_target("https://93.184.216.34/", origin)


def test_private_dns_answer_is_rejected():
    origin = ("https", "private.example", 443)
    with pytest.raises(ValueError, match="Non-public"):
        validate_target(
            "https://private.example/",
            origin,
            resolver=lambda _host: {"10.0.0.7"},
        )


def test_mixed_public_and_private_dns_answers_are_rejected():
    origin = ("https", "mixed.example", 443)
    with pytest.raises(ValueError, match="Non-public"):
        validate_target(
            "https://mixed.example/",
            origin,
            resolver=lambda _host: {"93.184.216.34", "192.168.1.10"},
        )


def test_cross_origin_request_is_rejected_before_dns():
    origin = ("https", "example.com", 443)
    with pytest.raises(ValueError, match="Cross-origin"):
        validate_target("https://169.254.169.254/latest/meta-data/", origin)


def test_unsupported_schemes_and_url_credentials_are_rejected():
    with pytest.raises(ValueError):
        _origin("file:///etc/passwd")
    with pytest.raises(ValueError, match="credentials"):
        _origin("https://user:pass@example.com/")


def test_redirect_to_different_host_is_blocked():
    requests_seen = []

    class RedirectHandler(BaseHTTPRequestHandler):
        def do_GET(self):
            requests_seen.append(self.path)
            if self.path == "/redirect":
                self.send_response(302)
                self.send_header(
                    "Location",
                    f"http://localhost:{self.server.server_port}/landing",
                )
                self.end_headers()
                return

            if self.path == "/landing":
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.end_headers()
                self.wfile.write(b"<title>must not be received</title>")
                return

            self.send_error(404)

        def log_message(self, *_args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), RedirectHandler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    url = f"http://127.0.0.1:{server.server_port}/redirect"
    try:
        with pytest.raises(FetchBlockedError, match="stopped by policy") as blocked_error:
            asyncio.run(fetch_static(
                url,
                private_test_hosts=frozenset({"127.0.0.1"}),
            ))
        assert len(blocked_error.value.response_events) == 1
        assert blocked_error.value.response_events[0]["status"] == 302
        assert blocked_error.value.response_events[0]["url"] == url

        # The redirect target must be rejected by the route policy before the
        # local server receives it. Returning 200 from /landing makes a missed
        # interception observable instead of creating an endless redirect loop.
        assert requests_seen == ["/redirect"]
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)
def test_cross_origin_subresource_is_blocked_and_javascript_stays_off():
    url = "http://127.0.0.1:8000/cross"
    fixtures = {
        url: {
            "status": 200,
            "headers": {"content-type": "text/html; charset=utf-8"},
            "body": (
                "<title>fixture</title><h1>Static fixture</h1>"
                '<img src="http://localhost:8000/pixel">'
                "<script>document.title='SCRIPT-RAN'</script>"
            ),
        },
        "http://127.0.0.1:8000/favicon.ico": {
            "status": 204,
            "headers": {},
            "body": "",
        },
    }
    try:
        result = asyncio.run(fetch_static(
            url,
            private_test_hosts=frozenset({"127.0.0.1"}),
            _test_responses=fixtures,
        ))
    except Exception as exc:
        if os.getenv("GITHUB_ACTIONS", "").lower() != "true" and "ERR_BLOCKED_BY_ADMINISTRATOR" in str(exc):
            pytest.skip("The execution environment blocks Chromium loopback navigation")
        raise
    assert result.javascript_enabled is False
    assert result.rendered_title == "fixture"
    assert result.blocked_resources
    assert any("localhost" in item["url"] for item in result.blocked_resources)
    assert "<script" not in result.static_text_html.lower()
    assert result.complete is True  # Complete for the declared main-document-only scope.
    assert result.blocked_resources


def test_text_only_derivative_omits_active_markup_and_hashes_are_stable():
    import hashlib

    raw = '<h1>safe</h1><script>alert(1)</script><form action="https://evil.example"><input></form><a href="javascript:alert(1)" onclick="alert(2)">bad</a>'
    body_hash = hashlib.sha256(raw.encode()).hexdigest()
    static_text, fragment_hash, document_hash, omissions = make_static_text_representation(
        raw, body_hash, "https://example.com/"
    )
    assert "<script" not in static_text.lower()
    assert "<form" not in static_text.lower()
    assert "javascript:" not in static_text.lower()
    assert "onclick=" not in static_text.lower()
    assert "alert(1)" not in static_text
    assert "alert(2)" not in static_text
    assert "safe" in static_text
    assert "Omitted content and behavior" in static_text
    assert any(item["feature"] == "script" for item in omissions)
    assert any(item["feature"] == "event_handler" for item in omissions)
    assert len(fragment_hash) == len(document_hash) == 64


def test_self_closing_script_cannot_leak_script_text_into_derivative():
    raw = "<h1>safe</h1><script/>secret_code()<p>later text</p>"
    static_text, _, _, omissions = make_static_text_representation(
        raw, "0" * 64, "https://example.com/"
    )
    assert "safe" in static_text
    assert "secret_code" not in static_text
    assert "later text" not in static_text
    assert any(item["feature"] == "script" for item in omissions)



def test_same_origin_redirect_records_each_response_separately():
    requests_seen = []

    class RedirectHandler(BaseHTTPRequestHandler):
        def do_GET(self):
            requests_seen.append(self.path)
            if self.path == "/redirect":
                self.send_response(302)
                self.send_header("Location", f"http://127.0.0.1:{self.server.server_port}/landing")
                self.send_header("Content-Type", "text/plain")
                self.end_headers()
                self.wfile.write(b"redirect response body")
                return
            if self.path == "/landing":
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.end_headers()
                self.wfile.write(b"<title>landed</title><h1>Final document</h1>")
                return
            self.send_error(404)

        def log_message(self, *_args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), RedirectHandler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    url = f"http://127.0.0.1:{server.server_port}/redirect"
    final_url = f"http://127.0.0.1:{server.server_port}/landing"
    try:
        result = asyncio.run(fetch_static(
            url,
            private_test_hosts=frozenset({"127.0.0.1"}),
        ))
        assert result.final_url == final_url
        assert result.redirect_chain == [url, final_url]
        assert len(result.redirect_responses) == 1
        redirect = result.redirect_responses[0]
        assert redirect["url"] == url
        assert redirect["status"] == 302
        assert redirect["body"] == b"redirect response body"
        assert redirect["redirect_chain"] == [url]
        assert any(
            header["name"].lower() == "location" and header["value"] == final_url
            for header in redirect["headers"]
        )
        assert requests_seen == ["/redirect", "/landing"]
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)
