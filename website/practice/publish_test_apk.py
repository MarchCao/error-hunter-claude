from pathlib import Path
import hashlib, shutil, sys

root=Path(__file__).parent / "public"
name="error-hunter-claude-v0.2.0-c1-3cd534b4-debug.apk"
sha="246c13f9d04ed4f6bf90c6a6ed2a5615bbacbdf7a7e2071d6253139759b04104"
source=Path(sys.argv[1])/"dist"/name
assert source.is_file() and source.stat().st_size==12276606
assert hashlib.sha256(source.read_bytes()).hexdigest()==sha
dest=root/"test-download"/name
assert not dest.exists(), "refuse to replace immutable APK"
dest.parent.mkdir(exist_ok=True)
shutil.copyfile(source,dest)
index=root/"index.html"
s=index.read_text()
anchor='<section class="release" aria-labelledby="release-title">'
assert s.count(anchor)==1 and "test-download/" not in s
test_section='<section class="release" aria-labelledby="device-test-title"><div class="eyebrow">个人实机验收 · 非正式版</div><h2 id="device-test-title">V0.2 实机测试版</h2><p>Android 7 及以上 · 11.7 MiB · Claude版 · 自动化测试已通过。</p><a class="cta" href="/test-download/'+name+'" download>下载测试 APK</a><p class="small">构建提交：3cd534b4。公开测试密钥签名，仅用于测试，不用于家庭正式数据；安装前请备份，勿安装来自其他来源的同名包。AI识别需要单独配置代理。</p><p class="small">SHA-256: '+sha+'</p></section>'
index.write_text(s.replace(anchor,test_section+anchor,1).replace("暂未开放下载","正式版暂未开放下载",1))
h=root/"_headers"
h.write_text(h.read_text()+'\n/test-download/*\n  Content-Type: application/vnd.android.package-archive\n  Content-Disposition: attachment\n  Cache-Control: public, max-age=3600\n')
print("PASS: exact verified CI APK staged")
