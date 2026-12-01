from pathlib import Path
from html.parser import HTMLParser
import json
import re

root=Path(__file__).parent/"public"
manifest=json.loads((root/"update/version.json").read_text())
assert manifest=={"schema_version":1,"channel":"family-beta","available":False,"latest":None}, "Unreleased baseline must not publish an APK"
class Links(HTMLParser):
    def handle_starttag(self, tag, attrs):
        attrs=dict(attrs)
        for key in ("href","src"):
            value=attrs.get(key,"")
            if not value.startswith("/"): continue
            p=root/value.lstrip("/")
            if value.endswith("/"): p=p/"index.html"
            assert p.is_file(), f"Broken local link: {value}"
for p in root.rglob("*.html"):
    Links().feed(p.read_text())
    assert "haice.top" not in p.read_text()
    assert "<form" not in p.read_text()
assert not list(root.rglob("*.apk"))
assert "no-store" in (root/"_headers").read_text()
assert (root/"404.html").exists()
assert "link.hidden=false" in (root/"release.js").read_text()
print("PASS: static links, closed release manifest, no APK/form, headers and 404")

catalog=json.loads((root/"resources/catalog.json").read_text())
assert catalog["schema_version"]==1 and catalog["sync"]["status"]=="awaiting_authorized_source"
assert catalog["resources"]==[] and catalog["updated_at"] is None
assert all(s["access"]=="official_portal" and s["url"].startswith("https://basic.smartedu.cn/") for s in catalog["sources"])
assert not list(root.rglob("*.pdf")), "No textbook files may be published in this baseline"
assert "/resources/" in (root/"index.html").read_text()
print("PASS: resource center, official source links, empty authorized download catalog")
