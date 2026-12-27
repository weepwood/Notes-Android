import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createHash, randomBytes } from 'node:crypto'
import { createBroker, readConfig } from './service.mjs'

const random = () => randomBytes(32).toString('base64url')
const config = readConfig({NOTES_AUTH_ORIGIN:'https://login.example.org',
  GITHUB_CLIENT_ID:'notes-synthetic', GITHUB_CLIENT_SECRET:random()})
const verifier = random()
const challenge = createHash('sha256').update(verifier).digest('base64url')
const token = { access_token:random(),refresh_token:random(),expires_in:28800,refresh_token_expires_in:15811200 }

async function fixture(t, stub) {
  const calls = []
  let clock = 1234
  const server = createBroker(config, async (url,opts)=>{
    calls.push({url,opts,form:Object.fromEntries(opts.body)})
    return stub ? stub() : Response.json({...token, private_reference:random()})
  },()=>clock)
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve))
  t.after(()=>server.close())
  const base = 'http://127.0.0.1:'+server.address().port
  const send = (path,options={})=>fetch(base+path,{...options,redirect:'manual'})
  const post = (path,b)=>send('/v1/'+path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(b)})
  async function begin() {
    const started = await post('start',{challenge})
    assert.equal(started.status,200)
    const {session,open} = await started.json()
    const url = '/oauth/begin?open='+open
    const r = await send(url)
    assert.equal(r.status,302)
    const cookie = r.headers.get('set-cookie')
    assert.match(cookie,/HttpOnly; Secure; SameSite=Lax/)
    const target = new URL(r.headers.get('Location'))
    assert.equal(target.origin,'https://github.com')
    assert.equal(target.pathname,'/login/oauth/authorize')
    const q = target.searchParams
    assert.equal(q.get('client_id'),config.clientId)
    assert.equal(q.get('redirect_uri'),config.origin+'/oauth/callback')
    assert.equal(q.get('code_challenge_method'),'S256')
    assert.equal(q.get('code_challenge'),challenge)
    assert.equal(q.get('scope'),'offline_access')
    assert.equal(q.has('client_secret'),false)
    const code=random()
    const callback='/oauth/callback?code='+code+'&state='+q.get('state')
    const visit=(path=callback)=>send(path,{headers:{cookie:cookie.split(';')[0]}})
    async function complete(){
      const r = await visit()
      assert.equal(r.status,200)
      assert.equal(r.headers.get('cache-control'),'no-store')
      assert.equal(r.headers.get('referrer-policy'),'no-referrer')
      assert.match(r.headers.get('set-cookie'),/^__Host-notes=; Max-Age=0;/)
      const html=await r.text()
      for (const value of [config.clientSecret,code,session,verifier,token.access_token]) assert(!html.includes(value))
      return {html,ticket:/\?ticket=([\w-]+)"/.exec(html)[1], pin:/<b [^>]+>(\d{8})/.exec(html)[1]}
    }
    return {session,code,visit,callback,complete,url}
  }
  return {calls,post,send,begin,advance:ms=>{clock+=ms}}
}

test('validated origin and Android asset links',async t=>{
  assert.throws(()=>readConfig({NOTES_AUTH_ORIGIN:'http://example.org'}))
  const {send}=await fixture(t)
  const r=await send('/.well-known/assetlinks.json')
  const target=(await r.json())[0].target
  assert.equal(target.package_name,'com.weepwood.yuquecapture')
  assert.equal(target.sha256_cert_fingerprints[0].split(':').length,32)
  assert.equal((await send('/health')).status,200)
})
test('App Link ticket, bound PKCE and one-time exchange',async t=>{
  const {calls,post,begin}=await fixture(t)
  const {session,code,visit,complete}=await begin()
  const {ticket}=await complete()
  assert.equal((await visit()).status,400)
  assert.equal((await post('exchange',{session,ticket,verifier:random()})).status,400)
  const requests=await Promise.all([1,2].map(()=>post('exchange',{session,ticket,verifier})))
  assert.deepEqual(requests.map(r=>r.status).sort(),[200,400])
  assert.deepEqual(await requests.find(r=>r.ok).json(),token)
  assert.equal(calls.length,1)
  const {form,url,opts}=calls[0]
  assert.equal(url,'https://github.com/login/oauth/access_token')
  assert.equal(opts.redirect,'error')
  assert.equal(form.code_verifier,verifier)
  assert.equal(form.code,code)
  assert.equal(form.client_secret,config.clientSecret)
})
test('fallback code is scoped to original session',async t=>{
  const {post,begin}=await fixture(t)
  const a=await begin(),b=await begin()
  const {pin,ticket}=await a.complete()
  await b.complete()
  assert.equal((await post('exchange',{session:b.session,verifier,ticket})).status,403)
  assert.equal((await post('exchange',{session:a.session,verifier,pin})).status,200)
  assert.equal((await post('exchange',{session:a.session,verifier,pin})).status,400)
})
test('browser binding, replay, cancellation and timeout',async t=>{
  const {post,send,begin,advance,calls}=await fixture(t)
  const a=await begin()
  assert.equal((await send(a.url)).status,400)
  assert.equal((await send(a.callback)).status,400)
  const denied=await a.visit(a.callback+'&error=access_denied')
  assert.equal(denied.status,400)
  assert.match(denied.headers.get('set-cookie'),/^__Host-notes=; Max-Age=0;/)
  assert.doesNotMatch(await denied.text(),/<a |<b /)
  assert.equal((await a.visit()).status,400)
  const b=await begin()
  const {pin}=await b.complete()
  advance(120_001)
  assert.equal((await post('exchange',{session:b.session,verifier,pin})).status,400)
  const c=await begin()
  advance(600_001)
  assert.equal((await c.visit()).status,400)
  assert.equal(calls.length,0)
})
test('limited attempts and rejected malformed input',async t=>{
  const {send,begin,post,calls}=await fixture(t)
  const a=await begin()
  const {pin}=await a.complete()
  for(let i=0;i<5;i++) assert.equal((await post('exchange',{session:a.session,verifier,pin:'wrong'})).status,403)
  assert.equal((await post('exchange',{session:a.session,verifier,pin})).status,400)
  assert.equal((await post('start',{challenge:'short'})).status,400)
  assert.equal((await send('/v1/start',{method:'POST',body:'{}'})).status,400)
  assert.equal((await post('refresh',{refresh_token:'x'.repeat(5000)})).status,400)
  assert.equal(calls.length,0)
})
test('refresh rotates both credentials and forwards only expected fields',async t=>{
  const {post,calls}=await fixture(t)
  const refresh_token=random()
  const r=await post('refresh',{refresh_token,extra:'unused'})
  assert.deepEqual(await r.json(),token)
  assert.deepEqual(calls[0].form,{client_id:config.clientId,client_secret:config.clientSecret,
    refresh_token,grant_type:'refresh_token'})
})
test('no sensitive upstream failures in responses or blind retry',async t=>{
  for(const [stub,status] of [[()=>Response.json({error:'bad_refresh_token',access_token:random()}),401],
    [()=>Response.json({access_token:random()}),401],[()=>{throw Error(config.clientSecret)},502]]){
    const {post,calls}=await fixture(t,stub)
    const r=await post('refresh',{refresh_token:random()})
    assert.equal(r.status,status)
    assert.equal(calls.length,1)
    const body=await r.json()
    assert.deepEqual(Object.keys(body),['error'])
    assert(!body.error.includes(config.clientSecret))
  }
})
test('separate Android environments, strict callback origin and no untrusted form input', async t=>{
  const env={NOTES_AUTH_ORIGIN:config.origin,GITHUB_CLIENT_ID:config.clientId,GITHUB_CLIENT_SECRET:random()}
  for(const origin of ['https://api.github.com','https://github.com','https://login..example.com',
    'https://login.example.com/sub','https://name@login.example.com','https://login.example.com:444',
    'https://login-.example.com','https://-login.example.com']) {
    assert.throws(()=>readConfig({...env,NOTES_AUTH_ORIGIN:origin}))
  }
  const debug={...env,NOTES_ANDROID_PACKAGE:config.pkg+'.debug'}
  assert.throws(()=>readConfig(debug))
  const cert=Array(32).fill('12').join(':')
  assert.equal(readConfig({...debug,NOTES_ANDROID_SHA256:cert}).cert,cert)
  const {send,calls}=await fixture(t)
  for(const [headers,body] of [
    [{'content-type':'text/plain'},'{}'],
    [{'content-type':'application/json',origin:'https://example.org'},JSON.stringify({challenge})],
    [{'content-type':'application/json'},'{"challenge":"'+'a'.repeat(8300)+'"}'],
    [{'content-type':'application/json'},Uint8Array.of(0xc0,0x80)]
  ]) {
    assert.equal((await send('/v1/start',{method:'POST',headers,body})).status,400)
  }
  assert.equal((await send('/v1/start?bad=1',{method:'POST'})).status,404)
  assert.equal((await send('/v1/refresh')).status,404)
  assert.equal(calls.length,0)
})
test('only a unique browser state and exactly one handoff method',async t=>{
  const {begin,send,post}=await fixture(t)
  const flow=await begin()
  const other=await begin()
  assert.equal((await flow.visit(flow.callback+'&state=second')).status,400)
  assert.equal((await flow.visit(other.callback)).status,400)
  const {ticket,pin,html}=await flow.complete()
  assert.match(html,/<a [^>]*target="_blank" rel="noopener noreferrer"[^>]*>返回小记<\/a>/)
  assert.equal((await post('exchange',{session:flow.session,ticket,pin,verifier})).status,400)
  assert.equal((await post('exchange',{session:flow.session,ticket,verifier})).status,200)
  const fallback=await send('/android/complete?ticket='+ticket)
  assert.equal(fallback.status,200)
  const message=await fallback.text()
  assert.match(message,/关闭这个标签页/)
  assert(!message.includes(ticket) && !message.includes(pin))
})
test('rate limiting returns a retry window and recovers without logging a body',async t=>{
  const {post,send,advance,calls}=await fixture(t)
  for(let i=0;i<120;i++) assert.equal((await post('start',{challenge})).status,200)
  const limited=await post('start',{challenge})
  assert.equal(limited.status,429)
  assert.equal(limited.headers.get('retry-after'),'60')
  assert.equal((await send('/health')).status,200)
  advance(61_000)
  assert.equal((await post('start',{challenge})).status,200)
  assert.equal(calls.length,0)
})
