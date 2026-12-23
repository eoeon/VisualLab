import { policyPublished, policyPage } from "./2026-12-19-policy-pages.mjs"

const metrics = "views reach likes comments shares saved reposts total_interactions profile_activity profile_visits follows".split(" ")
const graph = "https://graph.facebook.com/v27.0/"
const callback = "/oauth/meta/callback"
// Supply the raw URI to URLSearchParams exactly once in both OAuth requests.
const redirectUri = env => env.ORIGIN + callback
// The second object contains only the current random credential digest. It has
// an independent SQLite history. A restore of either database alone fails closed.
const witnessName = "device-revisions-v1"
const persistent = env => env.CONNECTIONS_APPROVED==="yes" &&
  env.RECOVERY_GUARD_APPROVED==="yes" && opaque(env.CONNECTION_KEY_HEX) &&
  env.CONNECTION_KEY_HEX!==env.KEY_HEX && env.BISU_CONFIG_VERIFIED==="yes"

function metaDeadline(data,requestedAt) {
  if (data.expires_in == null || data.expires_in === 0) return null
  if (!Number.isSafeInteger(data.expires_in) || data.expires_in <= 0 ||
      !Number.isSafeInteger(requestedAt+data.expires_in*1000)) return 0
  return requestedAt+data.expires_in*1000
}

async function deviceCipher(env,deviceKey) {
  const root=await crypto.subtle.importKey("raw",utf.encode(env.CONNECTION_KEY_HEX),"HKDF",false,["deriveKey"])
  return crypto.subtle.deriveKey({name:"HKDF",hash:"SHA-256",salt:utf.encode(deviceKey),
    info:utf.encode("Visual Lab connection v1 "+env.APP_ID)},root,
    {name:"AES-GCM",length:256},false,["encrypt","decrypt"])
}

async function checkGrantIdentity(env,link) {
  if (link.business!==env.BUSINESS_ID || link.ig!==env.IG_ID || link.config!==env.CONFIG_ID)
    throw new Stop(403,"BINDING_MISMATCH")
  if (link.validUntil!=null && link.validUntil<=Date.now()) throw new Stop(401,"META_AUTH")
  const me=await query(link.token,"me",{fields:"client_business_id"},{stage:"BUSINESS_CHECK"})
  verifyIdentity(me,"client_business_id",env.BUSINESS_ID,{},"business")
  const list=await query(link.token,"me/assigned_instagram_accounts",{fields:"id,username"},{stage:"ACCOUNT_CHECK"})
  const current=verifyAssignedAccount(list,env.IG_ID,{})
  return typeof current.username==="string" ? current.username : ""
}

const sessionLife = 900000
const idleLife = 30*86400000
const grantDeadline = link => Math.min(Date.now()+idleLife,link.validUntil??Infinity)
const sessionDeadline = link => Math.min(Date.now()+sessionLife,link.validUntil??Infinity)

const utf = new TextEncoder()
const iso = t => new Date(t).toISOString()
const random = () => hex(crypto.getRandomValues(new Uint8Array(32)))
const uuid = () => crypto.randomUUID()
const hex = bytes => Array.from(bytes, n => n.toString(16).padStart(2,"0")).join("")
const hash = async text => hex(new Uint8Array(await crypto.subtle.digest("SHA-256", utf.encode(text))))
const opaque = s => typeof s === "string" && /^[a-f0-9]{64}$/.test(s)
const id = s => typeof s === "string" && /^\d{1,32}$/.test(s)
class Stop extends Error { constructor(status,issue) { super(); this.status = status; this.issue=issue } }
function check(ok, status=400) { if (!ok) throw new Stop(status) }
const safe = {"cache-control":"private, no-store","referrer-policy":"no-referrer","x-content-type-options":"nosniff",
  "content-security-policy":"default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"}
const json = (data,status=200) => Response.json(data,{status,headers:safe})
const redirect = (location,cookie) => new Response(null,{status:303,headers:{...safe,location,"set-cookie":cookie}})
async function bytes(r,max) {
  check(r.body && Number(r.headers.get("content-length")||0)<=max,413)
  const reader=r.body.getReader(), parts=[]
  let size=0
  try {
    while(true) {
      const {done,value}=await reader.read()
      if(done) break
      size+=value.length
      check(size<=max,413)
      parts.push(value)
    }
  } finally { await reader.cancel() }
  const out=new Uint8Array(size)
  let pos=0
  for(const part of parts) { out.set(part,pos); pos+=part.length }
  return out
}
async function input(r) {
  check(r.headers.get("content-type")?.startsWith("application/json") && !r.headers.has("origin"))
  try { return JSON.parse(new TextDecoder().decode(await bytes(r,1024))) }
  catch { throw new Stop(400) }
}
const errorNumber = value => Number.isInteger(value) && value >= 0 && value <= 2147483647 ? value : null
// Only trust the original decimal digits. A JSON number may already have rounded
// by the time a reviver receives it, even if it compares equal as a JS Number.
class NumericId {
  constructor(source) { this.source = source }
}
function preserveId(key, value, context) {
  if ((key==="client_business_id" || key==="id") && typeof value==="number") {
    return new NumericId(context?.source)
  }
  return value
}
function identityType(value) {
  if (value===undefined) return "MISSING"
  if (value===null) return "NULL"
  if (value instanceof NumericId) return "NUMBER"
  if (Array.isArray(value)) return "ARRAY"
  if (typeof value==="string") return "STRING"
  if (typeof value==="boolean") return "BOOLEAN"
  return "OBJECT"
}
function verifyIdentity(record, field, expected, diagnostic, prefix) {
  const value = Object.hasOwn(record,field) ? record[field] : undefined
  const numeric = value instanceof NumericId
  const digits = numeric ? value.source : value
  diagnostic[prefix+"Type"] = identityType(value)
  let result
  if (numeric && digits===undefined) result = "NO_SOURCE"
  else if (typeof digits!=="string" || !/^[1-9][0-9]{0,31}$/.test(digits)) result = "INVALID"
  else result = digits===expected ? "MATCH" : "MISMATCH"
  diagnostic[prefix+"Check"] = result
  if (result==="NO_SOURCE" || result==="INVALID") diagnostic.kind = "INVALID_ID"
  check(result==="MATCH",403)
}
async function upstream(url,init={},diagnostic) {
  check(url.startsWith(graph),502)
  if (diagnostic) Object.assign(diagnostic,{kind:"META_NETWORK",http:null,content:null,parsed:null,code:null,subcode:null})
  const r=await fetch(url,{...init,redirect:"manual",signal:AbortSignal.timeout(12000),cache:"no-store"})
  const type = r.headers.get("content-type")?.split(";")[0].trim().toLowerCase()
  const content = type === "application/json" ? "JSON" : type === "text/javascript" ? "JAVASCRIPT"
    : type === "text/html" ? "HTML" : type === "text/plain" ? "TEXT" : type ? "OTHER" : "ABSENT"
  if (diagnostic) Object.assign(diagnostic,{http:r.status,content,kind:"WORKER_RESPONSE"})
  if(r.status>=300 && r.status<400) {
    if (diagnostic) diagnostic.kind = "META_REDIRECT"
    await r.body?.cancel()
    throw new Stop(502)
  }
  const status = r.status===429 ? 429 : r.status===401 || r.status===403 ? 401 : null
  if (status && !diagnostic) throw new Stop(status,status===401?"META_AUTH":undefined)
  let data
  try {
    if (content!=="JSON" && content!=="JAVASCRIPT") {
      await r.body?.cancel()
      throw new Stop(502)
    }
    if (diagnostic) diagnostic.kind = "WORKER_BODY"
    const raw = await bytes(r,1048576)
    if (diagnostic) { diagnostic.kind = "WORKER_JSON"; diagnostic.parsed = false }
    // Meta can label JSON as text/javascript. Parse data only, with the same byte limit.
    const identityQuery = diagnostic?.stage==="BUSINESS_CHECK" || diagnostic?.stage==="ACCOUNT_CHECK"
    data=JSON.parse(new TextDecoder("utf-8",{fatal:true}).decode(raw), identityQuery ? preserveId : undefined)
    check(data!==null && typeof data==="object" && !Array.isArray(data),502)
    if (diagnostic) Object.assign(diagnostic,{
      parsed:true,code:errorNumber(data?.error?.code),subcode:errorNumber(data?.error?.error_subcode),
      kind:!r.ok || data?.error ? "META_API" : "OK"
    })
  } catch (error) {
    if (status) throw new Stop(status)
    throw error
  }
  if (status) throw new Stop(status)
  if(data?.error?.code===190) throw new Stop(401,"META_AUTH")
  if([4,17,32,613].includes(data?.error?.code)) throw new Stop(429)
  if(r.status===400 && data?.error?.code===100) throw new Stop(422)
  check(r.ok && !data?.error,502)
  return data
}
async function query(token,path,params,diagnostic,budget) {
  const read=()=>{
    if(budget) {
      check(budget.requests<45,429)
      budget.requests++
    }
    return upstream(graph+path+"?"+new URLSearchParams(params),{headers:{Authorization:"Bearer "+token}},diagnostic)
  }
  try { return await read() } catch(e) {
    if(e.status!==502) throw e
    await new Promise(resolve=>setTimeout(resolve,350))
    return read()
  }
}
function verifyAssignedAccount(accounts, expected, diagnostic) {
  const rows = accounts.data
  if (!Array.isArray(rows)) diagnostic.accounts = "INVALID"
  else if (accounts.paging?.next) diagnostic.accounts = "PAGED"
  else if (rows.length===0) diagnostic.accounts = "EMPTY"
  else if (rows.length>1) diagnostic.accounts = "MULTIPLE"
  else if (!rows[0] || typeof rows[0]!=="object" || Array.isArray(rows[0])) diagnostic.accounts = "INVALID"
  else diagnostic.accounts = "ONE"
  check(diagnostic.accounts==="ONE",403)
  verifyIdentity(rows[0],"id",expected,diagnostic,"ig")
  return rows[0]
}
async function diagnoseBusinessMismatch(token, expected, diagnostic) {
  const probe = {stage:"ACCOUNT_CHECK"}
  try {
    // Inspect only Meta's assigned-asset IDs. No media read or session can follow this probe.
    const accounts = await upstream(graph+"me/assigned_instagram_accounts?fields=id",
      {headers:{Authorization:"Bearer "+token}},probe)
    verifyAssignedAccount(accounts,expected,probe)
  } catch {
    // Keep the original business error even if the optional probe fails.
  }
  for (const key of ["accounts","igType","igCheck"]) {
    if (probe[key]!==undefined) diagnostic[key]=probe[key]
  }
}
async function exchange(env,code,diagnostic) {
  // Only this server-to-server request may carry the app secret. Never retry or surface the URL.
  check(env.SERVER_GET_APPROVED==="yes",503)
  const params=new URLSearchParams({
    client_id:env.APP_ID,client_secret:env.APP_SECRET,code,redirect_uri:redirectUri(env)
  })
  const requestedAt=Date.now()
  const data=await upstream(graph+"oauth/access_token?"+params,{method:"GET",
    headers:{"Cache-Control":"no-store","Referrer-Policy":"no-referrer"}},diagnostic)
  const token=data?.access_token
  diagnostic.kind = "TOKEN_MISSING"
  check(typeof token==="string" && token.length>0,401)
  diagnostic.tokenReceived = true
  diagnostic.stage = "BUSINESS_CHECK"
  const me=await query(token,"me",{fields:"client_business_id"},diagnostic)
  diagnostic.kind = "BUSINESS_MISMATCH"
  try { verifyIdentity(me,"client_business_id",env.BUSINESS_ID,diagnostic,"business") }
  catch (error) {
    if (diagnostic.businessCheck==="MISMATCH")
      await diagnoseBusinessMismatch(token,env.IG_ID,diagnostic)
    throw error
  }
  diagnostic.stage = "ACCOUNT_CHECK"
  const accounts=await query(token,"me/assigned_instagram_accounts",{fields:"id,username"},diagnostic)
  diagnostic.kind = "ACCOUNT_MISMATCH"
  const account = verifyAssignedAccount(accounts,env.IG_ID,diagnostic)
  diagnostic.kind = "OK"
  return {token,business:env.BUSINESS_ID,ig:env.IG_ID,config:env.CONFIG_ID,validUntil:metaDeadline(data,requestedAt),
    username:typeof account.username==="string" ? account.username : "",accountKey:uuid(),images:{}}
}
async function collect(link,expires,limit,budget,prior) {
  const parents=[], observations=[], images={}
  const seen=new Set(prior?.seen)
  const pending=[...(prior?.pending??[])]
  let after=prior?.after??null
  let exhausted=prior?.exhausted??false
  let pages=0
  while(parents.length<limit && budget.requests<=37) {
    if(!pending.length) {
      if(exhausted || pages>=3) break
      const list=await query(link.token,link.ig+"/media",{fields:"id,media_type,media_product_type,timestamp",limit:25,...(after?{after}:{})},null,budget)
      check(Array.isArray(list.data) && list.data.length<=25,502)
      pending.push(...list.data)
      pages++
      const next=list.paging?.next ? list.paging?.cursors?.after : null
      check(!list.paging?.next || typeof next==="string" && next.length>0 && next.length<=2048 && next!==after,502)
      after=next??null
      exhausted=!after
      // Preserve room for the current album and potential metric fallback.
      if(budget.requests>37) break
    }
    while(pending.length && parents.length<limit && budget.requests<=37) {
      const p=pending.shift()
      if(p.media_type!=="CAROUSEL_ALBUM" || p.media_product_type!=="FEED" || seen.has(p.id)) continue
      check(id(p.id),502)
      seen.add(p.id)
      const rows=await query(link.token,p.id+"/children",{fields:"id,media_type",limit:25},null,budget)
      if(rows.paging?.next || rows.data.length<2 || rows.data.length>20 || rows.data.some(c=>c.media_type!=="IMAGE")) continue
      const parentKey=uuid()
      const children=rows.data.map((c,responsePosition)=>{
        check(id(c.id) && !seen.has(c.id),502)
        seen.add(c.id)
        const childKey=uuid()
        images[childKey]={id:c.id,parent:p.id}
        return {childKey,parentKey,mediaType:"IMAGE",responsePosition,displayPosition:null,localImageKey:null}
      })
      parents.push({parentKey,accountKey:link.accountKey,mediaType:"CAROUSEL_ALBUM",productType:"FEED",
        postedAt:iso(p.timestamp),seriesKey:null,promoted:"UNKNOWN",sponsored:"UNKNOWN",reposted:"UNKNOWN",imageMatch:"UNCONFIRMED",children})
      // Keep the reach denominator and actions in a single actual observation batch.
      const paired=["reach","saved","shares","profile_visits","follows"]
      const groups=[metrics]
      for(const names of groups) {
        let values
        try { values=(await query(link.token,p.id+"/insights",{metric:names.join(",")},null,budget)).data }
        catch(e) {
          if(e.status!==502 && e.status!==422) throw e
          if(e.status===422 && names===metrics) {
            groups.push(paired,metrics.filter(name=>!paired.includes(name)))
            continue
          }
        }
        if(values) {
          check(Array.isArray(values) && new Set(values.map(v=>v.name)).size===values.length,502)
          check(values.every(row=>names.includes(row.name) && (!row.id || row.id.split("/")[0]===p.id)),502)
        }
        const now=iso(Date.now()), batchKey=uuid()
        for(const metric of names) {
          const row=values?.find(v=>v.name===metric)
          const candidates=[]
          if(row?.values?.length===1) candidates.push(row.values[0]?.value)
          if(row?.total_value && Object.hasOwn(row.total_value,"value")) candidates.push(row.total_value.value)
          const raw=candidates[0]
          const ok=Number.isSafeInteger(raw) && raw>=0 && candidates.every(v=>v===raw) && !(row.values?.length>1)
          const missing=values && (!row || (!row.values?.length && !row.total_value))
          observations.push({observationKey:uuid(),parentKey,batchKey,metric,unit:metric==="reach"?"ACCOUNTS":"COUNT",
            period:row?.period==="lifetime"?"LIFETIME":"UNKNOWN",breakdown:"NONE",scope:"UNKNOWN",
            observedAt:now,collectedAt:now,state:ok?"VALUE":missing?"MISSING":"ERROR",value:ok?raw:null,
            reason:ok?null:missing?"EMPTY":values?"INVALID_VALUE":"REQUEST_FAILED"})
        }
      }
    }
  }
  return {images,position:{seen,pending,after,exhausted},bundle:{schemaVersion:1,bundleKey:prior?.bundleKey??uuid(),accountKey:link.accountKey,transport:"OAUTH",source:"API",
    apiVersion:"v27.0",collectedAt:iso(Date.now()),expiresAt:iso(expires),parents,observations}}
}
async function image(link,child) {
  check(child,404)
  for(let attempt=0;attempt<2;attempt++) {
    const page=await query(link.token,child.parent+"/children",{fields:"id,media_type,media_url",limit:25})
    const item=page.data.find(c=>c.id===child.id && c.media_type==="IMAGE")
    check(item?.media_url,404)
    const u=new URL(item.media_url)
    check(u.protocol==="https:" && !u.port && !u.username && !u.password &&
      (u.hostname.endsWith(".cdninstagram.com") || u.hostname.endsWith(".fbcdn.net")),502)
    const r=await fetch(u,{redirect:"manual",cache:"no-store",signal:AbortSignal.timeout(12000)})
    if(!attempt && [401,403,404,410].includes(r.status)) { await r.body?.cancel(); continue }
    const type=r.headers.get("content-type")?.split(";")[0]
    check(r.status===200 && ["image/jpeg","image/png","image/webp"].includes(type),502)
    return new Response(await bytes(r,8*1024*1024),{headers:{...safe,"content-type":type}})
  }
}
export default {
  async fetch(req,env) {
    const u=new URL(req.url)
    if(u.origin!==env.ORIGIN || u.protocol!=="https:") return json({},403)
    const published = policyPublished(env)
    if(published && (req.method==="GET" || req.method==="HEAD")) {
      if(u.pathname==="/") return new Response(null,{status:302,headers:{...safe,location:u.origin+"/privacy"}})
      if(u.pathname==="/robots.txt") return new Response(req.method==="HEAD"?null:
        "User-agent: *\nAllow: /privacy\nAllow: /data-deletion\nDisallow: /\n", {
          headers:{...safe,"content-type":"text/plain; charset=utf-8"}
        })
    }
    if(u.pathname==="/privacy" || u.pathname==="/data-deletion") {
      if(!published) return json({},404)
      if(req.method!=="GET" && req.method!=="HEAD") return json({},405)
      return new Response(req.method==="HEAD"?null:policyPage(u.pathname,u.origin,persistent(env)), {
        headers:{...safe,"content-type":"text/html; charset=utf-8"}
      })
    }
    if(u.pathname==="/.well-known/assetlinks.json" && /^([A-F0-9]{2}:){31}[A-F0-9]{2}$/.test(env.CERT_SHA256))
      return json([{relation:["delegate_permission/common.handle_all_urls"],target:{namespace:"android_app",
        package_name:"com.example.visuallab",sha256_cert_fingerprints:[env.CERT_SHA256]}}])
    if(!published || ![env.READ_CONFIG_VERIFIED,env.META_PROCESSING_APPROVED,env.SERVER_GET_APPROVED].every(v=>v==="yes") ||
       ![env.APP_ID,env.CONFIG_ID,env.BUSINESS_ID,env.IG_ID].every(id) || !env.APP_SECRET || !opaque(env.KEY_HEX)) return json({},503)
    try {
      return await env.STUDIO.get(env.STUDIO.idFromName("single-creator")).fetch(req)
    } catch { return json({},503) }
  }
}

export class Studio {
  constructor(state,env) {
    this.store=state.storage
    this.env=env
    this.sql=this.store.sql
    this.sql.exec("CREATE TABLE IF NOT EXISTS vault(k TEXT PRIMARY KEY, kind TEXT, deadline INTEGER, body TEXT, uses INTEGER)")
    // Old rows are never used by this version. SQLite point-in-time recovery may retain historical data.
    this.sql.exec("DELETE FROM vault WHERE kind IN ('return','session')")
    this.activeCredentials = new Map()
    this.rotating=new Set()
    this.witness=!!state.id && !!env.STUDIO && state.id.toString()===env.STUDIO.idFromName(witnessName).toString()
    this.key=crypto.subtle.importKey("raw",Uint8Array.from(env.KEY_HEX.match(/../g),x=>parseInt(x,16)),"AES-GCM",false,["encrypt","decrypt"])
  }
  // This route runs only on the independent witness object. The public fetch
  // entry always selects single-creator, never this object or a caller-supplied ID.
  async witnessRequest(req) {
    check(req.method==="POST" && req.url==="https://internal.invalid/revision",404)
    const {op,k,prior,next,deadline}=await input(req)
    check(opaque(k))
    const row=this.sql.exec("SELECT body,deadline FROM vault WHERE kind='revision' AND k=?",k).toArray()[0]
    if(op==="forget") {
      this.sql.exec("DELETE FROM vault WHERE k=? AND kind='revision'",k)
      return json({result:"gone"})
    }
    check(opaque(next) && Number.isSafeInteger(deadline) && deadline>Date.now())
    if(op==="init") {
      check(!row,409)
    } else {
      check(op==="advance" && opaque(prior))
      if(!row || row.deadline<=Date.now()) return json({result:"missing"})
      if(row.body===next) return json({result:"committed"})
      if(row.body!==prior) return json({result:"conflict"})
    }
    this.sql.exec("INSERT OR REPLACE INTO vault VALUES(?,'revision',?,?,0)",k,deadline,next)
    await this.schedule()
    return json({result:"ok"})
  }
  async revision(op,k,prior,next,deadline) {
    const ns=this.env.STUDIO
    const result=await ns.get(ns.idFromName(witnessName)).fetch("https://internal.invalid/revision",
      {method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify({op,k,prior,next,deadline})})
    check(result.ok,503)
    return (await result.json()).result
  }
  grant(k) {
    return this.sql.exec("SELECT body,deadline FROM vault WHERE k=? AND kind='grant'",k).toArray()[0]
  }
  forgetSessions(k) {
    for(const [key,row] of this.activeCredentials)
      if(row.kind==="session" && row.value.grantKey===k) this.activeCredentials.delete(key)
  }
  async forgetGrant(k) {
    this.forgetSessions(k)
    // A failed witness deletion must remain retryable. Invalidate the active
    // row locally before the await, while retaining a deletion marker.
    this.sql.exec("UPDATE vault SET body='' WHERE k=? AND kind='grant'",k)
    await this.revision("forget",k)
    this.sql.exec("DELETE FROM vault WHERE k=? AND kind='grant' AND body=''",k)
  }
  async enroll(link,deviceKey,head) {
    check(opaque(deviceKey) && opaque(head) && head!==deviceKey)
    const k=await hash(deviceKey)
    const deadline=grantDeadline(link)
    check(deadline>Date.now() && !this.grant(k),403)
    const {token,business,ig,config,accountKey,validUntil}=link
    const body=await this.seal(k,{token,business,ig,config,accountKey,validUntil,head},
      await deviceCipher(this.env,deviceKey))
    await this.revision("init",k,null,head,deadline)
    this.sql.exec("INSERT INTO vault VALUES(?,'grant',?,?,0)",k,deadline,body)
    await this.schedule()
    return k
  }
  async rotate(req,bearer) {
    const {deviceKey,next,accountKey}=await input(req)
    check(opaque(deviceKey) && opaque(next) && typeof accountKey==="string")
    const k=await hash(deviceKey)
    const current=await hash(bearer)
    check(current!==next)
    if(this.rotating.has(k)) throw new Stop(409,"PAGE_BUSY")
    this.rotating.add(k)
    try {
      const row=this.grant(k)
      if(!row?.body || row.deadline<=Date.now()) throw new Stop(401,"GRANT_EXPIRED")
      const cipher=await deviceCipher(this.env,deviceKey)
      // Before restoring both databases, retire the connection secret outside
      // SQLite. An earlier generation must never be accepted as a fallback.
      let link
      try { link=await this.open(k,row.body,cipher) }
      catch (e) {
        if(e.name!=="OperationError") throw e
        throw new Stop(401,"REVISION_MISMATCH")
      }
      if(link.accountKey!==accountKey) throw new Stop(403,"BINDING_MISMATCH")
      // A retry never returns a bearer for a consumed proof. Only the client
      // holding the pre-committed successor can perform the next exchange.
      if(link.head===next) throw new Stop(409,"ROTATION_COMMITTED")
      if(link.head!==current) throw new Stop(401,"PROOF_REUSED")
      const window="renew-"+k
      const limit=this.sql.exec("SELECT uses,deadline FROM vault WHERE k=?",window).toArray()[0]
      if(!limit || limit.deadline<=Date.now())
        this.sql.exec("INSERT OR REPLACE INTO vault VALUES(?,'rate',?,'',1)",window,Date.now()+60000)
      else {
        check(limit.uses<8,429)
        this.sql.exec("UPDATE vault SET uses=uses+1 WHERE k=?",window)
      }
      await this.schedule()
      // Persist the proposed digest before advancing the independent copy.
      // Recovery after a lost RPC can finish this exact transition only.
      if(link.pending && link.pending!==next) throw new Stop(401,"PROOF_REUSED")
      const deadline=grantDeadline(link)
      if(deadline<=Date.now()) throw new Stop(401,"GRANT_EXPIRED")
      const staged=await this.seal(k,{...link,pending:next},cipher)
      const committed=await this.seal(k,{...link,head:next,pending:undefined},cipher)
      const change=(from,to,expiry)=>{
        const count=this.sql.exec("UPDATE vault SET body=?, deadline=? WHERE k=? AND body=? AND deadline>?",
          to,expiry,k,from,Date.now()).rowsWritten
        if(count!==1) throw new Stop(401,"GRANT_EXPIRED")
      }
      change(row.body,staged,row.deadline)
      const result=await this.revision("advance",k,current,next,deadline)
      if(result!=="ok" && !(result==="committed" && link.pending===next))
        throw new Stop(401,"REVISION_MISMATCH")
      change(staged,committed,deadline)
      this.forgetSessions(k)
      await this.schedule()
      if(result==="committed") throw new Stop(409,"ROTATION_COMMITTED")
      let username
      try { username=await checkGrantIdentity(this.env,link) }
      catch(e) {
        if(e.status===401 || e.status===403) {
          await this.forgetGrant(k)
          throw new Stop(e.status,e.status===403?"BINDING_MISMATCH":"META_AUTH")
        }
        throw new Stop(e.status===429?429:503)
      }
      if(this.grant(k)?.body!==committed) throw new Stop(401,"GRANT_EXPIRED")
      const expires=sessionDeadline(link)
      check(expires>Date.now(),401)
      const session=await this.putCredential("session",{...link,username,images:{},grantKey:k},expires)
      if(this.grant(k)?.body!==committed) {
        this.forgetSessions(k)
        throw new Stop(401,"GRANT_EXPIRED")
      }
      return json({session,accountKey,username,expiresAt:iso(expires),
        images:this.env.MEDIA_PROCESSING_APPROVED==="yes",faces:this.env.FACE_PROCESSING_APPROVED==="yes"})
    } finally { this.rotating.delete(k) }
  }
  async seal(k,value,cipher=this.key) {
    const iv=crypto.getRandomValues(new Uint8Array(12))
    const data=await crypto.subtle.encrypt({name:"AES-GCM",iv,additionalData:utf.encode(k)},await cipher,utf.encode(JSON.stringify(value)))
    return hex(iv)+btoa(Array.from(new Uint8Array(data),b=>String.fromCharCode(b)).join(""))
  }
  async open(k,text,cipher=this.key) {
    const iv=Uint8Array.from(text.slice(0,24).match(/../g),x=>parseInt(x,16))
    const data=Uint8Array.from(atob(text.slice(24)),c=>c.charCodeAt(0))
    return JSON.parse(new TextDecoder().decode(await crypto.subtle.decrypt({name:"AES-GCM",iv,additionalData:utf.encode(k)},await cipher,data)))
  }
  async put(kind,value,deadline) {
    const ticket=random(), k=await hash(ticket), body=await this.seal(k,value)
    check(deadline>Date.now(),401)
    this.sql.exec("INSERT INTO vault VALUES(?,?,?,?,0)",k,kind,deadline,body)
    await this.schedule()
    return ticket
  }
  async schedule() {
    const disk = this.sql.exec("SELECT MIN(deadline) AS t FROM vault").one().t ?? Infinity
    const memory = Math.min(...Array.from(this.activeCredentials.values(), row => row.deadline))
    const next = Math.min(disk,memory)
    if(Number.isFinite(next)) await this.store.setAlarm(next)
  }
  async alarm() {
    this.sql.exec("DELETE FROM vault WHERE deadline<=?",Date.now())
    this.pruneCredentials()
    await this.schedule()
  }
  pruneCredentials(now = Date.now()) {
    for(const [key,row] of this.activeCredentials) {
      if(row.deadline<=now) this.activeCredentials.delete(key)
    }
  }
  async putCredential(kind,value,deadline) {
    const ticket = random()
    const key = await hash(ticket)
    this.pruneCredentials()
    check(this.activeCredentials.size<256,429)
    this.activeCredentials.set(key,{kind,value,deadline,uses:0})
    try { await this.schedule() }
    catch(error) { this.activeCredentials.delete(key); throw error }
    return ticket
  }
  async readCredential(kind,ticket,consume=false) {
    check(opaque(ticket),401)
    const key = await hash(ticket)
    const row = this.activeCredentials.get(key)
    const now=Date.now()
    this.pruneCredentials(now)
    if (kind==="session" && row?.kind===kind && row.deadline<=now) throw new Stop(401,"SESSION_EXPIRED")
    if (row?.kind!==kind) throw new Stop(401,kind==="session"?"SESSION_UNAVAILABLE":undefined)
    if(consume) this.activeCredentials.delete(key)
    return {key,row}
  }
  isCurrent(key,row) {
    return this.activeCredentials.get(key)===row && row.deadline>Date.now()
  }
  async read(kind,ticket,consume=false) {
    check(opaque(ticket),401)
    const k=await hash(ticket)
    const row=this.sql.exec("SELECT * FROM vault WHERE k=? AND kind=? AND deadline>?",k,kind,Date.now()).toArray()[0]
    check(row,401)
    if(consume) this.sql.exec("DELETE FROM vault WHERE k=?",k)
    return {...row,value:await this.open(k,row.body)}
  }
  async fetch(req) {
    try { return this.witness ? await this.witnessRequest(req) : await this.route(req) }
    catch (error) {
      const status = error instanceof Stop ? error.status : 502
      if (status === 401 && req.method === "GET" && new URL(req.url).pathname === callback) {
        return new Response(`<!doctype html>
<html lang="ko">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Visual Lab · Instagram 연결</title>
<main>
<h1>Instagram 연결을 다시 시작하세요</h1>
<p>로그인 요청이 만료되었거나 이미 사용되었습니다. 로그인은 시작 후 5분 안에 완료해야 합니다.</p>
<p>Visual Lab 앱으로 돌아가 대기 중인 로그인은 취소하고 Instagram 연결을 다시 시작하세요.</p>
</main>
</html>`, {status, headers:{...safe, "content-type":"text/html; charset=utf-8"}})
      }
      if (error instanceof Stop && error.issue) {
        return new Response("{}",{status,headers:{...safe,"content-type":"application/json","X-VL-Issue":error.issue}})
      }
      return json({},status)
    }
  }
  async route(req) {
    const u=new URL(req.url), route=req.method+" "+u.pathname, env=this.env
    const one=name=>{check(u.searchParams.getAll(name).length===1);return u.searchParams.get(name)}
    if(route==="POST /auth/start") {
      const {challenge}=await input(req)
      check(opaque(challenge))
      const key="rate"+Math.floor(Date.now()/60000)
      this.sql.exec("INSERT INTO vault VALUES(?,'rate',?,'',1) ON CONFLICT(k) DO UPDATE SET uses=uses+1",key,Date.now()+60000)
      check(this.sql.exec("SELECT uses FROM vault WHERE k=?",key).one().uses<=12,429)
      const diagnosticId = uuid()
      return json({entry:await this.put("entry",{challenge,diagnosticId},Date.now()+300000),diagnosticId})
    }
    if(route==="GET /auth/browser") {
      const {value,deadline}=await this.read("entry",one("entry"),true)
      const cookie=random()
      const state=await this.put("state",{...value,binding:await hash(cookie)},deadline)
      const params=new URLSearchParams({client_id:env.APP_ID,config_id:env.CONFIG_ID,redirect_uri:redirectUri(env),response_type:"code",prompt:"login",state})
      return redirect("https://www.facebook.com/dialog/oauth?"+params,"__Host-vl="+cookie+"; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=300")
    }
    if(route==="GET "+callback) {
      const cookies=(req.headers.get("cookie")||"").split(/;\s*/).filter(c=>c.startsWith("__Host-vl="))
      check(cookies.length===1,401)
      const {value}=await this.read("state",one("state"),true)
      check(value.binding===await hash(cookies[0].slice(10)),401)
      const denied=u.searchParams.has("error")
      check(denied!==u.searchParams.has("code"))
      let link=null, failure=403
      const diagnostic = {id:value.diagnosticId,callback:"VERIFIED",stage:"CODE_EXCHANGE",
        kind:"WORKER_CONFIG",tokenReceived:false}
      if(!denied) {
        const code=one("code")
        check(code && code.length<=4096)
        try { link=await exchange(env,code,diagnostic) } catch(e) { failure=e instanceof Stop?e.status:502 }
      } else {
        one("error")
        diagnostic.kind = "META_DENIED"
      }
      diagnostic.ticket = link ? "AUTH" : "ERROR"
      const ticket=await this.putCredential("return",{challenge:value.challenge,link,failure,diagnostic},Date.now()+60000)
      return redirect(env.ORIGIN+"/app/complete?ticket="+ticket,"__Host-vl=; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=0")
    }
    if(route==="GET /app/complete") {
      const t=one("ticket")
      check(opaque(t))
      return new Response('<meta charset=utf-8><a href="'+env.ORIGIN+'/app/complete?ticket='+t+'">Visual Lab으로 돌아가기</a>',{headers:{...safe,"content-type":"text/html; charset=utf-8"}})
    }
    if(route==="POST /auth/finish") {
      const {ticket,verifier,deviceKey,head}=await input(req)
      const {row:{value}}=await this.readCredential("return",ticket,true)
      check(opaque(verifier) && value.challenge===await hash(verifier),401)
      const diagnostic = {...value.diagnostic,verifier:"VERIFIED"}
      if (!value.link) return json({diagnostic:{...diagnostic,session:"NOT_ISSUED"}},value.failure)
      const expires=sessionDeadline(value.link)
      check(expires>Date.now(),401)
      const remembered=persistent(env) && deviceKey!==undefined
      if(remembered) value.link.grantKey=await this.enroll(value.link,deviceKey,head)
      let session
      try { session = await this.putCredential("session",value.link,expires) }
      catch (error) {
        return json({diagnostic:{...diagnostic,stage:"SESSION_FINISH",kind:"WORKER_SESSION",session:"NOT_ISSUED"}},
          error instanceof Stop ? error.status : 502)
      }
      return json({session,remembered,diagnostic:{...diagnostic,session:"ISSUED"},expiresAt:iso(expires),username:value.link.username,
        accountKey:value.link.accountKey,images:env.MEDIA_PROCESSING_APPROVED==="yes",faces:env.FACE_PROCESSING_APPROVED==="yes"})
    }
    const auth=req.headers.get("authorization")?.match(/^Bearer ([a-f0-9]{64})$/)
    if (!auth) throw new Stop(401,"REQUEST_INVALID")
    if(route==="DELETE /connection/device") {
      check(!u.search)
      // Keep deletion available during maintenance, even if renewals are disabled.
      const k=await hash(auth[1])
      if(persistent(env) || this.grant(k)) await this.forgetGrant(k)
      else this.forgetSessions(k)
      return json({deleted:true})
    }
    if(route==="POST /connection/renew") {
      check(persistent(env) && !u.search,503)
      return this.rotate(req,auth[1])
    }
    const {key:sessionKey,row}=await this.readCredential("session",auth[1])
    const {value:link,deadline}=row
    const drop=()=>this.activeCredentials.delete(sessionKey)
    if(route==="DELETE /connection") {
      drop()
      if(link.grantKey) await this.forgetGrant(link.grantKey)
      return json({deleted:true})
    }
    if(link.ig!==env.IG_ID || link.business!==env.BUSINESS_ID || link.config!==env.CONFIG_ID)
      throw new Stop(403,"BINDING_MISMATCH")
    check(row.uses<160,429)
    row.uses++
    const assertLive=()=>{
      if(!this.isCurrent(sessionKey,row))
        throw new Stop(401,Date.now()>=deadline?"SESSION_EXPIRED":"SESSION_UNAVAILABLE")
    }
    try {
      if(route==="POST /connection/resume") {
        check(!u.search)
        const proof=await input(req)
        assertLive()
        if(row.loadingPage || row.value!==link) throw new Stop(409,"PAGE_BUSY")
        if(proof?.accountKey!==link.accountKey || proof?.deadline!==deadline)
          throw new Stop(403,"BINDING_MISMATCH")
        // A cold client has no snapshots. Start a fresh dataset without renewing
        // the bearer, extending its deadline, or resetting the request budget.
        delete row.page
        row.value={...link,images:{}}
        return json({accountKey:link.accountKey,deadline,username:link.username,
          images:env.MEDIA_PROCESSING_APPROVED==="yes",faces:env.FACE_PROCESSING_APPROVED==="yes"})
      }
      if(route==="GET /v1/snapshot") {
        const limit=Number(env.ALBUM_LIMIT||3)
        check(Number.isInteger(limit) && limit>=1 && limit<=8)
        const keys=[...u.searchParams.keys()]
        check(keys.length===0 || keys.length===1 && keys[0]==="cursor",400)
        const cursor=u.searchParams.get("cursor")
        check(cursor===null || /^([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})$/.test(cursor),400)
        const pageResponse=(page,ms,requests)=>{
          const headers={...safe,"X-VL-Collect-Ms":String(ms),"X-VL-Graph-Requests":String(requests),
            "X-VL-Session-Requests":String(row.uses),"X-VL-Next":page.next??"end"}
          return page.bundle.parents.length ? Response.json(page.bundle,{headers}) :
            new Response(null,{status:204,headers})
        }
        const last=row.page
        if(last && last.cursor===cursor) return pageResponse(last,0,0)
        if(last ? last.next===null || last.next!==cursor : cursor!==null) throw new Stop(409,"CURSOR_MISMATCH")
        if(row.loadingPage) throw new Stop(409,"PAGE_BUSY")
        row.loadingPage=true
        try {
          const started=Date.now()
          const budget={requests:0}
          const {images,bundle,position}=await collect(link,deadline,limit,budget,last?.position)
          assertLive()
          check(row.value===link,409)
          const next=position.pending.length || !position.exhausted ? uuid() : null
          if(!last && !bundle.parents.length && !next) return json({},422)
          row.value={...link,images:{...link.images,...images}}
          row.page={cursor,bundle,next,position:{...position,bundleKey:bundle.bundleKey}}
          return pageResponse(row.page,Date.now()-started,budget.requests)
        } finally { row.loadingPage=false }
      }
      if(route.startsWith("GET /v1/image/")) {
        check(env.MEDIA_PROCESSING_APPROVED==="yes",403)
        const key=u.pathname.slice("/v1/image/".length)
        check(Object.hasOwn(link.images,key),404)
        const result=await image(link,link.images[key])
        assertLive()
        if(row.value!==link) throw new Stop(409,"PAGE_BUSY")
        return result
      }
      throw new Stop(404)
    } catch(e) {
      if(e.status===401) {
        drop()
        if(e.issue==="META_AUTH" && link.grantKey) await this.forgetGrant(link.grantKey)
      }
      if(route==="GET /v1/snapshot" && e.status===422) throw new Stop(502)
      throw e
    }
  }
}
