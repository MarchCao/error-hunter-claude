from pathlib import Path
from html.parser import HTMLParser
import json
import hashlib
import re

root=Path(__file__).parent/"public"
manifest=json.loads((root/"update/version.json").read_text())
assert manifest=={"schema_version":1,"channel":"family-beta","available":False,"latest":None}, "Stable channel must remain closed"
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
apks=list(root.rglob("*.apk"))
expected={'test-download/error-hunter-claude-v0.2.0-c1-fe117b03-debug.apk': '11f0065101a485951dcb7d3b37730743b89b9cd3f2d4e01234c6ee9f7965ba1e', 'test-download/error-hunter-claude-v0.2.0-c1-4dea2f47-debug.apk': 'a2059400c0d1f0eb36dd645012a8213ac8907846fc7d92977033b51436e18e21', 'test-download/error-hunter-claude-v0.2.0-c1-3cd534b4-debug.apk': '246c13f9d04ed4f6bf90c6a6ed2a5615bbacbdf7a7e2071d6253139759b04104', 'test-download/error-hunter-claude-v0.2.0-c1-1656c6d1-debug.apk': 'c2169be7ab10d8795953a49f24c4b56b77ab4976cf967c7fbb205b8e57b67cb9', 'test-download/error-hunter-claude-v0.2.0-c1-1cb02821-debug.apk': '282b5db4c751801de0ee6fe53d798bff0890fee3936fc4ede52c588f6765e973', 'test-download/error-hunter-claude-v0.2.0-c1-8ac25398-debug.apk': '6c32605ee5475109d2a030317bb45b0547c1b8f00beb67cc63d92ec2221708fb', 'test-download/error-hunter-claude-v0.2.0-c1-051fb691-debug.apk': 'e9591fae1a0c51105d46c71780f004773e3b1114bd23273c7c24ad41f5df0afc'}
assert {p.relative_to(root).as_posix() for p in apks}==set(expected)
for p in apks:
    assert hashlib.sha256(p.read_bytes()).hexdigest()==expected[p.relative_to(root).as_posix()]
assert "/test-download/error-hunter-claude-v0.2.0-c1-051fb691-debug.apk" in (root/"index.html").read_text()
assert "公开测试密钥签名" in (root/"index.html").read_text()
assert "no-store" in (root/"_headers").read_text()
assert (root/"404.html").exists()
assert "link.hidden=false" in (root/"release.js").read_text()
print("PASS: static links, closed stable manifest, exact test APK, no form, headers and 404")

catalog_bytes=(root/"resources/catalog.json").read_bytes()
assert catalog_bytes.isascii(), "Catalog JSON must be ASCII-safe for legacy browser previews"
catalog=json.loads(catalog_bytes.decode("ascii"))
assert [s["name"] for s in catalog["sources"]]==["国家中小学智慧教育平台 · 电子教材","国家中小学智慧教育平台 · 课程教学及课件"]
assert "/resources/catalog.json\n  Content-Type: application/json; charset=utf-8" in (root/"_headers").read_text()
assert "/update/version.json\n  Content-Type: application/json; charset=utf-8" in (root/"_headers").read_text()
assert catalog["schema_version"]==1 and catalog["sync"]["status"]=="awaiting_authorized_source"
assert catalog["resources"]==[] and catalog["updated_at"] is None
assert all(s["access"]=="official_portal" and s["url"].startswith("https://basic.smartedu.cn/") for s in catalog["sources"])
assert not list(root.rglob("*.pdf")), "No textbook files may be published in this baseline"
assert "/resources/" in (root/"index.html").read_text()
print("PASS: resource center, official source links, empty authorized download catalog")
