from pathlib import Path
import hashlib, shutil, sys

root=Path(__file__).parent / "public"
name="error-hunter-claude-v0.2.0-c1-1cb02821-debug.apk"
sha="282b5db4c751801de0ee6fe53d798bff0890fee3936fc4ede52c588f6765e973"
previous={
    "error-hunter-claude-v0.2.0-c1-fe117b03-debug.apk":"11f0065101a485951dcb7d3b37730743b89b9cd3f2d4e01234c6ee9f7965ba1e",
    "error-hunter-claude-v0.2.0-c1-4dea2f47-debug.apk":"a2059400c0d1f0eb36dd645012a8213ac8907846fc7d92977033b51436e18e21",
    "error-hunter-claude-v0.2.0-c1-3cd534b4-debug.apk":"246c13f9d04ed4f6bf90c6a6ed2a5615bbacbdf7a7e2071d6253139759b04104",
    "error-hunter-claude-v0.2.0-c1-1656c6d1-debug.apk":"c2169be7ab10d8795953a49f24c4b56b77ab4976cf967c7fbb205b8e57b67cb9",
}
source=Path(sys.argv[1])/"dist"/name
assert source.is_file()
assert 0 < source.stat().st_size < 25*1024*1024
assert hashlib.sha256(source.read_bytes()).hexdigest()==sha
dest=root/"test-download"/name
assert not dest.exists()
for old,oldsha in previous.items():
    assert hashlib.sha256((dest.parent/old).read_bytes()).hexdigest()==oldsha
shutil.copyfile(source,dest)
index=root/"index.html"
s=index.read_text()
start=s.index('<section class="release" aria-labelledby="device-test-title">')
end=s.index('<section class="release" aria-labelledby="release-title">',start)
section=('<section class="release" aria-labelledby="device-test-title"><div class="eyebrow">个人实机验收 · 非正式版</div>'
'<h2 id="device-test-title">V0.2 C2 错题闭环测试版</h2><p>2026-12-03 · Android 7 及以上 · 187 项自动化测试通过（含重复环境覆盖）。</p>'
f'<a class="cta" href="/test-download/{name}" download>下载最新测试 APK</a>'
'<p class="small">构建提交：1cb0282。新增首页快速拍照、整页手动框选及红笔辅助定位、批量草稿、自动判分、连续复习、本地变式、错题筛选与紧凑 PDF。整页 AI 自动识别入口尚未开放；真实模型效果尚未验收。本包不含私有教材 PDF。公开测试密钥签名，仅用于测试；覆盖安装前请备份，不要卸载旧版。</p>'
f'<p class="small">SHA-256: {sha}</p>'
f'<p class="small"><a href="/test-download/error-hunter-claude-v0.2.0-c1-fe117b03-debug.apk" download>上一版测试 APK（fe117b03）</a></p></section>')
index.write_text(s[:start]+section+s[end:])
check=root.parent/"check_site.py"
s=check.read_text()
a=s.index('apks=list(root.rglob("*.apk"))')
b=s.index('assert "公开测试密钥签名"',a)
expected={"test-download/"+k:v for k,v in (previous|{name:sha}).items()}
replacement=f'''apks=list(root.rglob("*.apk"))
expected={expected!r}
assert {{p.relative_to(root).as_posix() for p in apks}}==set(expected)
for p in apks:
    assert hashlib.sha256(p.read_bytes()).hexdigest()==expected[p.relative_to(root).as_posix()]
assert "/test-download/{name}" in (root/"index.html").read_text()
'''
check.write_text(s[:a]+replacement+s[b:])
print("PASS: exact CI-tested family AI APK staged; old builds retained; stable channel closed")
