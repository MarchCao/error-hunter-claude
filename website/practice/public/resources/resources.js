"use strict";
(async()=>{
 const status=document.getElementById("resource-status"),list=document.getElementById("resource-list");
 try {
  const r=await fetch("/resources/catalog.json",{cache:"no-store",credentials:"omit",redirect:"error"});
  if(!r.ok)throw Error("http");
  const m=await r.json();
  if(m.schema_version!==1||!Array.isArray(m.resources))throw Error("schema");
  for(const x of m.resources){
   if(x.access!=="authorized_download"||x.distribution_authorized!==true||typeof x.title!=="string"||typeof x.download_url!=="string"||!/^\/resources\/files\/[A-Za-z0-9._-]+\.pdf$/.test(x.download_url)||!/^[a-f0-9]{64}$/.test(x.sha256)||!Number.isSafeInteger(x.size_bytes)||x.size_bytes<=0)continue;
   const li=document.createElement("li"),a=document.createElement("a"),details=document.createElement("p");
   a.href=x.download_url;a.textContent=x.title;details.textContent=[x.grade,x.subject,x.edition,x.volume].filter(Boolean).join(" · ");
   li.append(a,details);list.append(li);
  }
  if(list.children.length)status.textContent="已提供 "+list.children.length+" 项经核实的资源。";
 }catch{status.textContent="目录暂时无法读取，请从官方入口获取或手动导入。";}
})();
