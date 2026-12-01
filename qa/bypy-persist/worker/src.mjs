// Single-account credential vault. No logs, no public UI, no token in URL.
const enc = new TextEncoder();
const dec = new TextDecoder();
const reply = (status, value) => new Response(JSON.stringify(value), {
  status, headers: {"Content-Type":"application/json","Cache-Control":"no-store","X-Content-Type-Options":"nosniff"}
});
function hex(s) {
  if (typeof s !== "string" || !/^[a-f0-9]{64}$/i.test(s)) throw Error("bad configuration");
  return Uint8Array.from(s.match(/../g), x => parseInt(x,16));
}
function validToken(t) {
  return t && typeof t === "object" && !Array.isArray(t) &&
    typeof t.access_token === "string" && t.access_token.length > 0 &&
    typeof t.refresh_token === "string" && t.refresh_token.length > 0 &&
    JSON.stringify(t).length <= 16000;
}
async function allowed(req, env) {
  if (!/^[a-f0-9]{64}$/i.test(env.VAULT_BEARER || "")) return false;
  const v = req.headers.get("Authorization") || "";
  if (v.length !== 71 || !v.startsWith("Bearer ")) return false;
  const a= new Uint8Array(await crypto.subtle.digest("SHA-256",enc.encode(v.slice(7))));
  const b= new Uint8Array(await crypto.subtle.digest("SHA-256",enc.encode(env.VAULT_BEARER)));
  let n=0; for(let i=0;i<a.length;i++) n |= a[i]^b[i]; return n===0;
}
export default {async fetch(req,env) {
  try {
    const u=new URL(req.url);
    if (u.pathname !== "/v1/state" || u.search || !["GET","PUT"].includes(req.method)) return reply(404,{error:"not_found"});
    if (!(await allowed(req,env))) return reply(401,{error:"unauthorized"});
    hex(env.VAULT_KEY);
    return await env.VAULT.get(env.VAULT.idFromName("single-bypy-account")).fetch(req);
  } catch {return reply(503,{error:"vault_unavailable"});}
}};
export class Vault {
  constructor(ctx,env){this.ctx=ctx;this.env=env;}
  async key(){return crypto.subtle.importKey("raw",hex(this.env.VAULT_KEY),"AES-GCM",false,["encrypt","decrypt"]);}
  async fetch(req){
    try {
      if (!(await allowed(req,this.env))) return reply(401,{error:"unauthorized"});
      if(new URL(req.url).pathname!=="/v1/state" || !["GET","PUT"].includes(req.method)) return reply(404,{error:"not_found"});
      let data;
      if(req.method==="PUT"){
        if(!req.headers.get("Content-Type")?.startsWith("application/json")) return reply(415,{error:"content_type"});
        const reader=req.body?.getReader(); if(!reader)return reply(400,{error:"invalid_state"});
        const parts=[];let size=0;
        while(true){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>20000){await reader.cancel();return reply(413,{error:"too_large"});}parts.push(value);}
        const buf=new Uint8Array(size);let pos=0;for(const p of parts){buf.set(p,pos);pos+=p.byteLength;}
        try{data=JSON.parse(dec.decode(buf));}catch{return reply(400,{error:"invalid_json"});}
        if(!Number.isSafeInteger(data?.revision)||data.revision<0||!validToken(data.token))return reply(400,{error:"invalid_state"});
      }
      // Serialize storage access, never perform external network I/O in this block.
      return await this.ctx.blockConcurrencyWhile(async()=>{
        const prev=await this.ctx.storage.get("state");
        const rev=prev?.revision??0;
        if(req.method==="GET"){
          if(!prev)return reply(200,{revision:0,token:null});
          const clear=await crypto.subtle.decrypt({name:"AES-GCM",iv:new Uint8Array(prev.iv),additionalData:enc.encode("bypy:"+rev)},await this.key(),new Uint8Array(prev.cipher));
          return reply(200,{revision:rev,token:JSON.parse(dec.decode(clear))});
        }
        if(data.revision!==rev)return reply(409,{error:"revision_conflict"});
        // No reset route; initialize only once. Subsequent writes must match revision.
        const next=rev+1,iv=crypto.getRandomValues(new Uint8Array(12));
        const cipher=await crypto.subtle.encrypt({name:"AES-GCM",iv,additionalData:enc.encode("bypy:"+next)},await this.key(),enc.encode(JSON.stringify(data.token)));
        await this.ctx.storage.put("state",{revision:next,iv:Array.from(iv),cipher:Array.from(new Uint8Array(cipher))});
        return reply(200,{revision:next});
      });
    }catch{return reply(503,{error:"vault_unavailable"});}
  }
}
