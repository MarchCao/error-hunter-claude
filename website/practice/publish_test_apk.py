from pathlib import Path
import hashlib, shutil, sys

root=Path(__file__).parent / "public"
name="error-hunter-claude-v0.2.0-c1-4dea2f47-debug.apk"
sha="a2059400c0d1f0eb36dd645012a8213ac8907846fc7d92977033b51436e18e21"
previous={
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
'<h2 id="device-test-title">V0.2 C2 家庭 AI 实机测试版</h2><p>Android 7 及以上 · Claude版 · Android 自动化测试及云端真实千问识别测试已通过。</p>'
f'<a class="cta" href="/test-download/{name}" download>下载最新家庭 AI 测试 APK</a>'
'<p class="small">构建提交：4dea2f47。内置家庭 AI 服务地址，无需填写 API Key 或代理地址；首次启用需要管理员批准设备，批准后点击检查授权。已有手动代理配置可保留。公开测试密钥签名，仅用于测试，升级前请备份。教材目录识别仍需选择目录页，尚非完整自动导入。</p>'
f'<p class="small">SHA-256: {sha}</p></section>')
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
