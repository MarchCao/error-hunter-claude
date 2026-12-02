from pathlib import Path
import hashlib, shutil, sys

root=Path(__file__).parent / "public"
name="error-hunter-claude-v0.2.0-c1-1656c6d1-debug.apk"
sha="c2169be7ab10d8795953a49f24c4b56b77ab4976cf967c7fbb205b8e57b67cb9"
old="error-hunter-claude-v0.2.0-c1-3cd534b4-debug.apk"
oldsha="246c13f9d04ed4f6bf90c6a6ed2a5615bbacbdf7a7e2071d6253139759b04104"
source=Path(sys.argv[1])/"dist"/name
assert source.is_file()
assert 0 < source.stat().st_size < 25*1024*1024
assert hashlib.sha256(source.read_bytes()).hexdigest()==sha
dest=root/"test-download"/name
assert not dest.exists()
assert hashlib.sha256((dest.parent/old).read_bytes()).hexdigest()==oldsha
shutil.copyfile(source,dest)
index=root/"index.html"
s=index.read_text()
start=s.index('<section class="release" aria-labelledby="device-test-title">')
end=s.index('<section class="release" aria-labelledby="release-title">',start)
section=('<section class="release" aria-labelledby="device-test-title"><div class="eyebrow">个人实机验收 · 非正式版</div>'
'<h2 id="device-test-title">V0.2 C2 实机测试版</h2><p>Android 7 及以上 · Claude版 · 自动化测试已通过。</p>'
f'<a class="cta" href="/test-download/{name}" download>下载最新测试 APK</a>'
'<p class="small">构建提交：1656c6d。新增备份保底、AI人工录入保护、教材批量目录及拖动。公开测试密钥签名，仅用于测试，安装前请备份。保留原代理配置；新安装仍须单独配置代理，云端默认配置尚未验证。</p>'
f'<p class="small">SHA-256: {sha}</p></section>')
index.write_text(s[:start]+section+s[end:])
check=root.parent/"check_site.py"
s=check.read_text()
a=s.index('apks=list(root.rglob("*.apk"))')
b=s.index('assert "公开测试密钥签名"',a)
replacement=f'''apks=list(root.rglob("*.apk"))
expected={{"test-download/{old}":"{oldsha}","test-download/{name}":"{sha}"}}
assert {{p.relative_to(root).as_posix() for p in apks}}==set(expected)
for p in apks:
    assert hashlib.sha256(p.read_bytes()).hexdigest()==expected[p.relative_to(root).as_posix()]
assert "/test-download/{name}" in (root/"index.html").read_text()
'''
check.write_text(s[:a]+replacement+s[b:])
print("PASS: exact verified C2 CI APK staged; stable channel closed")
