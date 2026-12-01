# 月度教材与课件目录更新方案（尚未启用）

调研对象：DanielHuang-ning/smartedu-textbook（MIT代码，作者明确禁止商业用途/二次分发教材/规模化爬取）；rainewhk/smartedu-download；happycola233/tchMaterial-parser；cjhdevact/FlyEduDownloader。暂不嵌入其非官方下载逻辑。2026-12-01 官方教材入口程序访问返回403，未确认官方授权目录/API。

## 当前版本
- /resources/：官方获取入口、可授权下载资源列表。
- /resources/catalog.json：schema_version=1，revision=0，updated_at=null，sync.status=awaiting_authorized_source。resources=[] 不是抓取失败，而是尚无已核实分发授权的资源。
- 不存教材文件、不存账号、不绕过鉴权，不发送儿童信息。
- 页面自动读取目录，APP后续可使用同一目录。未修改 Android。

## 将来启用自动更新
1. 确认官方或出版社书面允许的目录接口/资源列表；为每条来源明确目录使用权限、下载权限、是否可以再分发，确认软件许可证及条款。
2. 选取小学五年级数学、上下册及苏教版作为第一批，扩展课件后再扩大范围。根据官方ID、ISBN、版次、学期及版本去重；避免用书名覆盖不同版本。
3. Cloudflare Workers Cron Trigger（每月1日北京时间09:00，即 UTC 01:00，表达式 0 1 1 * *）或单独网站仓库默认分支的 GitHub Actions schedule。当前生产分支 website/practice 非默认分支；不能仅在该分支加 schedule 并声称已启用。暂不改 APP 的 main，不创建云资源。
4. 增量获取获授权的元数据；仅在文件分发授权明确后下载/存储；校验HTTPS来源、文件类型、大小、SHA256、页数、版权授权范围。仅支持许可内的访问，失败停止并保留上次有效目录；不自动删除旧版本、不更新手机本地教材。
5. 发布前验证目录结构、版本唯一性及文件实际可访问；成功后更新 revision、updated_at、last_success_at，提交 website/practice 或原子写 KV/对象存储；记录变化和失败，通知维护人。
6. 未获得分发授权但可公开链接的资源仅用 official_portal/官方阅读入口方式展示，不能包装成自动下载。

未来 resources 条目：id, title, grade, subject, edition, volume, isbn, source_id, source_url, distribution_authorized, access, download_url, size_bytes, sha256, license_reference, published_at。网站只展示 authorized_download 且经人工审核的同域 PDF。Cloudflare Pages 每文件25MiB限制；大文件需另外确认许可和存储方案。
