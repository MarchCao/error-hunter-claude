# Practice / 错题猎人官网（独立网站分支）

目标域名：https://practice.haicechina.com 。不使用 haice.top。
本分支仅负责网站，不改 Android/代理业务代码、不合并应用开发分支。
部署静态目录：website/practice/public。无构建依赖；不含 APK、签名密钥、API Key 或儿童数据。
默认 available=false；主页明确未发布，不开放注册、反馈、管理员、AI服务，不给出虚假下载链接。
隐私页为设计说明，正式内测前须核实运营主体、联系方式、儿童信息规则、供应商留存、备案等并替换为正式政策。

## Cloudflare Pages（仅适用于确认现有站点由该平台托管时）

优先核实原项目与自定义域名，保留已有内容及DNS。新项目可用 Direct Upload 上传 public 目录（或 CI 产物 ZIP），先检查平台预览网址，再添加自定义域名 practice.haicechina.com。已有域名绑定不得擅自覆盖。也可连接 GitHub 仓库，production branch=website/practice，build command 留空，output directory=website/practice/public。不同平台需映射安全响应头；_headers 为 Cloudflare Pages 格式。
实际托管商和DNS当前未确认，未进行生产部署。

## 版本信息契约 v1

GET /update/version.json
未发布：{"schema_version":1,"channel":"family-beta","available":false,"latest":null}
发布时 latest 包含 version_code (正整数)、version_name、package_name (正式包名，当前暂定 top.haice.errorhunter.claude)、apk_url (同域 /download/不可变文件名.apk)、size_bytes、sha256、signer_sha256 (均64位小写十六进制)；禁止 debug 包及公开测试签名。未来 APP 必须自行校验固定的可信签名和包名，不能只信服务器 JSON 的 signer_sha256。签名私钥不得放入网页、仓库或部署产物。
正式发布流程：完成CI及真机验收 → 私钥签名并检查版本/包名/证书 → 上传不可变APK → 验证下载字节与SHA256 → 更新版本JSON（关闭缓存） → 大陆真机访问和覆盖安装验证。失败时先设 available=false，阻止新下载；不承诺降级恢复。
大文件可改OSS/对象存储并使用同域路由；不能把未验证的 GitHub CI artifact 当成公开正式下载。
/api/v1/、/admin/、/feedback/ 尚未实现或发布；AI代理后续由独立HTTPS服务接入；当前APP代理根地址与未来路径前缀须另行适配。静态网站不得含任何密钥。

## 本地检查
python3 website/practice/check_site.py
python3 -m http.server 8080 --directory website/practice/public
