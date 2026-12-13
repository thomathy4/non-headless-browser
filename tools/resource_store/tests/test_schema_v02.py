from __future__ import annotations

import unittest
from html.parser import HTMLParser
from pathlib import Path


SCHEMA = Path(__file__).resolve().parents[2] / "specs" / "resource-receipt-schema-v0.2.html"


class MarkupAudit(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.tags = []
        self.attributes = []

    def handle_starttag(self, tag, attrs):
        self.tags.append(tag.lower())
        self.attributes.extend(name.lower() for name, _ in attrs)


class SchemaV02Tests(unittest.TestCase):
    def test_schema_has_expected_sections(self):
        source = SCHEMA.read_text(encoding="utf-8")
        parser = MarkupAudit()
        parser.feed(source)
        parser.close()
        self.assertIn("html", parser.tags)
        self.assertIn("main", parser.tags)
        self.assertIn("article", parser.tags)
        self.assertIn("script", source.lower())  # Prohibition is documented in prose.
        self.assertIn("payload-storage", source)
        self.assertIn("current-prototype-gap", source)

    def test_schema_document_has_no_executable_markup(self):
        parser = MarkupAudit()
        parser.feed(SCHEMA.read_text(encoding="utf-8"))
        parser.close()
        self.assertNotIn("script", parser.tags)
        self.assertFalse(any(name.startswith("on") for name in parser.attributes))


if __name__ == "__main__":
    unittest.main()
