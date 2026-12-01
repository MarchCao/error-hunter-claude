"use strict";
(async () => {
  const title=document.getElementById("release-title"), info=document.getElementById("release-info"), link=document.getElementById("download"), checksum=document.getElementById("checksum");
  try{
    const r=await fetch("/update/version.json",{cache:"no-store",credentials:"omit",redirect:"error"});
    if(!r.ok)throw Error("http");
    const m=await r.json();
    if(m.schema_version!==1||m.channel!=="family-beta"||m.available!==true)return;
    const v=m.latest;
    if(!v||v.package_name!=="top.haice.errorhunter.claude"||!Number.isSafeInteger(v.version_code)||v.version_code<=0||
      typeof v.version_name!=="string"||!v.version_name||v.version_name.length>80||
      typeof v.sha256!=="string"||!/^[a-f0-9]{64}$/.test(v.sha256)||
      typeof v.signer_sha256!=="string"||!/^[a-f0-9]{64}$/.test(v.signer_sha256)||
      !Number.isSafeInteger(v.size_bytes)||v.size_bytes<=0||typeof v.apk_url!=="string"||
      !/^\/download\/[A-Za-z0-9._-]+\.apk$/.test(v.apk_url))throw Error("invalid release");
    const u=new URL(v.apk_url,location.origin);
    if(u.origin!==location.origin)throw Error("origin");
    title.textContent="内测版 "+v.version_name;
    info.textContent="Android 安装包 · "+(v.size_bytes/1048576).toFixed(1)+" MB。覆盖安装前请备份数据。";
    checksum.textContent="SHA-256: "+v.sha256;
    link.href=u.href;link.hidden=false;
  }catch(e){info.textContent="暂时无法获取发布信息，请稍后重新打开页面。";}
})();
