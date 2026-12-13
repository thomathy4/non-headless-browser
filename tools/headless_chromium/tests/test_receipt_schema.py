from html.parser import HTMLParser
from pathlib import Path


SCHEMA = Path(__file__).resolve().parents[3] / "specs" / "resource-receipt-schema-v0.1.html"


class SchemaMarkup(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.tags = []
        self.attributes = []
        self.attribute_values = []
        self.ids = set()

    def handle_starttag(self, tag, attrs):
        self.tags.append(tag.lower())
        values = dict(attrs)
        self.attributes.extend(values)
        self.attribute_values.extend(value for value in values.values() if value is not None)
        if "id" in values:
            self.ids.add(values["id"])


def test_resource_receipt_schema_is_present_and_structured():
    source = SCHEMA.read_text(encoding="utf-8")
    parser = SchemaMarkup()
    parser.feed(source)
    parser.close()

    assert "html" in parser.tags
    assert "main" in parser.tags
    assert {
        "purpose",
        "identities",
        "receipt-fields",
        "html-contract",
        "payload",
        "derivatives",
        "links-and-history",
        "integrity",
        "out-of-scope",
    }.issubset(parser.ids)


def test_canonical_schema_contains_no_executable_script_or_event_attributes():
    source = SCHEMA.read_text(encoding="utf-8")
    parser = SchemaMarkup()
    parser.feed(source)
    parser.close()

    assert "script" not in parser.tags
    assert not any(name.lower().startswith("on") for name in parser.attributes)
    # Check executable URL attributes, not explanatory prose that names a prohibited scheme.
    assert not any(value.strip().lower().startswith("javascript:") for value in parser.attribute_values)
