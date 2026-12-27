import { createHash, randomBytes, randomInt, timingSafeEqual } from 'node:crypto'
import { createServer } from 'node:http'

const opaque = () => randomBytes(32).toString('base64url')
const valid = s => typeof s === 'string' && /^[a-zA-Z0-9_-]{43}$/.test(s)
const secret = s => typeof s === 'string' && /^[!-~]{8,2048}$/.test(s)
const hash = s => createHash('sha256').update(s, 'ascii').digest('base64url')
const equal = (a, b) => typeof a === 'string' && typeof b === 'string' &&
  /^[!-~]+$/.test(b) && a.length === b.length && timingSafeEqual(Buffer.from(a), Buffer.from(b))
const github = 'https://github.com/login/oauth'
const lifetime = 600_000
const clearBrowser = {'Set-Cookie':'__Host-notes=; Max-Age=0; Path=/; HttpOnly; Secure; SameSite=Lax'}
const releaseCert = 'DC:93:0F:85:69:A5:9E:66:46:BE:8E:E0:66:B9:DA:BE:4C:1A:5F:E1:87:14:E7:DE:B5:8D:23:8F:40:0B:11:96'

export function readConfig(env) {
  const { NOTES_AUTH_ORIGIN: origin, GITHUB_CLIENT_ID: clientId, GITHUB_CLIENT_SECRET: clientSecret } = env
  if (!origin || !/^https:\/\/[a-z0-9.-]+\.[a-z]+$/.test(origin) || new URL(origin).origin !== origin ||
      !clientId || !/^[a-zA-Z0-9_.-]{5,100}$/.test(clientId) || !secret(clientSecret)) {
    throw Error('Configure NOTES_AUTH_ORIGIN, GITHUB_CLIENT_ID and GITHUB_CLIENT_SECRET')
  }
  const host = new URL(origin).hostname
  if (host.length > 253 || ['github.com', 'api.github.com'].includes(host) ||
      host.split('.').some(label => !label || label.length > 63 || label.startsWith('-') || label.endsWith('-'))) {
    throw Error('Invalid authorization host')
  }
  const pkg = env.NOTES_ANDROID_PACKAGE || 'com.weepwood.yuquecapture'
  const cert = env.NOTES_ANDROID_SHA256 || releaseCert
  if (!/^com\.weepwood\.yuquecapture(\.debug)?$/.test(pkg) || !/^(?:[A-F0-9]{2}:){31}[A-F0-9]{2}$/.test(cert) ||
      (pkg.endsWith('.debug') && cert === releaseCert)) throw Error('Invalid Android signing configuration')
  return { origin, clientId, clientSecret, cert, pkg }
}

async function readBody(req) {
  if (req.headers['content-type']?.split(';')[0] !== 'application/json' || req.headers.origin) throw Error()
  const chunks = []
  let size = 0
  for await (const chunk of req) {
    size += chunk.length
    if (size > 8192) throw Error()
    chunks.push(chunk)
  }
  const body = JSON.parse(new TextDecoder('utf-8', {fatal:true}).decode(Buffer.concat(chunks)))
  if (!body || typeof body !== 'object' || Array.isArray(body)) throw Error()
  return body
}
function html(message) {
  return `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>小记 · GitHub 登录</title><body style="margin:10vh auto;padding:24px;max-width:420px;font:17px/1.7 sans-serif;color:#203e34">
<h2>小记 · GitHub 登录</h2>${message}</body></html>`
}

// A single, bounded in-memory session store. Losing it only cancels unfinished logins.
export function createBroker(config, upstream = fetch, now = Date.now) {
  const {origin, clientId, clientSecret, cert, pkg} = config
  const callback = origin + '/oauth/callback'
  const sessions = new Map()
  const byState = new Map()
  const byStart = new Map()
  const rates = new Map()
  function forget(s) {
    sessions.delete(s.id)
    byState.delete(s.state)
    byStart.delete(s.open)
  }
  function expire() {
    for (const s of sessions.values()) if (s.until <= now()) forget(s)
    for (const [addr, hit] of rates) if (hit.until <= now()) rates.delete(addr)
  }
  const cleanup = setInterval(expire, 30_000)
  cleanup.unref()

  async function grant(values, send) {
    let response, body
    try {
      response = await upstream(github + '/access_token', {
        method: 'POST', redirect: 'error', signal: AbortSignal.timeout(12_000),
        headers: {accept: 'application/json', 'content-type': 'application/x-www-form-urlencoded'},
        body: new URLSearchParams({client_id: clientId, client_secret: clientSecret, ...values})
      })
      if (!response.ok && response.status !== 400) return send(502, {error: 'upstream'})
      body = await response.json()
    } catch { return send(502, {error: 'upstream'}) }
    if (!body || body.error || !response.ok || !secret(body.access_token) || !secret(body.refresh_token) ||
        !Number.isSafeInteger(body.expires_in) || body.expires_in < 1 ||
        !Number.isSafeInteger(body.refresh_token_expires_in) || body.refresh_token_expires_in < 1) {
      return send(401, {error: 'reauthorize'})
    }
    return send(200, {access_token: body.access_token, refresh_token: body.refresh_token,
      expires_in: body.expires_in, refresh_token_expires_in: body.refresh_token_expires_in})
  }

  const server = createServer({maxHeaderSize: 8192, requestTimeout: 15_000, headersTimeout: 10_000}, async (req, res) => {
    function send(status, result, extra = {}) {
      const isPage = typeof result === 'string'
      res.writeHead(status, {
        'Content-Type': isPage ? 'text/html; charset=utf-8' : 'application/json',
        'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer',
        'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
        'X-Content-Type-Options': 'nosniff', ...extra
      })
      res.end(isPage ? html(result) : JSON.stringify(result))
    }
    const fail = () => send(400, {error: 'invalid_request'})
    const invalid = () => send(400, '本次登录已过期或无法核对。请回到小记重新发起。')
    try {
      expire()
      if (!req.url.startsWith('/') || req.url.startsWith('//')) return fail()
      const url = new URL(req.url, origin)
      if (url.origin !== origin) return fail()
      const {pathname, searchParams: q} = url
      const get = req.method === 'GET'
      if (get && pathname === '/health') return send(200, {ok:true})
      if (get && pathname === '/.well-known/assetlinks.json') return send(200, [{
        relation:['delegate_permission/common.handle_all_urls'],
        target:{namespace:'android_app',package_name:pkg,sha256_cert_fingerprints:[cert]}
      }])
      if (get && pathname === '/android/complete') return send(200, '如未自动返回小记，请关闭这个标签页，在原登录页查看 8 位一次性验证码，再回到小记输入。若原页面已关闭，请重新登录。')
      const addr = req.socket.remoteAddress
      // A reverse proxy has one socket address. Also rate-limit per client at the edge.
      const hit = rates.get(addr) || {count:0, until:now()+60_000}
      if (++hit.count > 120 || rates.size > 4096) return send(429, {error:'slow_down'}, {'Retry-After':'60'})
      rates.set(addr,hit)
      if (get && pathname === '/oauth/begin') {
        const s = byStart.get(q.get('open'))
        if (!s || q.getAll('open').length !== 1) return invalid()
        byStart.delete(s.open)
        s.browser = opaque()
        const params = new URLSearchParams({client_id:clientId, redirect_uri:callback, state:s.state,
          code_challenge:s.challenge, code_challenge_method:'S256', scope:'offline_access'})
        return send(302, '', {Location:github+'/authorize?'+params,
          'Set-Cookie':'__Host-notes='+s.browser+'; Max-Age=600; Path=/; HttpOnly; Secure; SameSite=Lax'})
      }
      if (get && pathname === '/oauth/callback') {
        const s = byState.get(q.get('state'))
        const cookie = /(?:^|;\s*)__Host-notes=([^;]+)/.exec(req.headers.cookie || '')?.[1]
        if (!s || !equal(s.browser,cookie) || q.getAll('state').length !== 1 || s.code) return invalid()
        byState.delete(s.state)
        if (q.has('error') || q.getAll('code').length !== 1 || !secret(q.get('code'))) {
          forget(s)
          return send(400, 'GitHub 没有完成授权。可以关闭页面，回到小记重新登录。', clearBrowser)
        }
        s.code = q.get('code')
        s.ticket = opaque()
        s.pin = String(randomInt(100_000_000)).padStart(8,'0')
        s.until = Math.min(s.until, now()+120_000)
        // Keep the one-time code visible if the browser handles the link instead of Android.
        return send(200, `<p>请在发起登录的手机上继续。</p>
          <p><a style="display:inline-block;background:#236a4b;color:white;border-radius:16px;padding:11px 20px;text-decoration:none" href="${origin}/android/complete?ticket=${s.ticket}" target="_blank" rel="noopener noreferrer">返回小记</a></p>
          <p>若无法打开，请回到小记输入一次性验证码</p><b style="font: bold 28px monospace">${s.pin}</b>
          <p>两分钟内有效。请勿转发验证码或此链接。</p>`,
        clearBrowser)
      }
      if (req.method !== 'POST' || url.search) return send(404,{error:'not_found'})
      const b = await readBody(req)
      if (pathname === '/v1/start') {
        if (!valid(b.challenge)) return fail()
        if (sessions.size >= 2048) return send(503, {error:'busy'})
        const s = {id:opaque(),open:opaque(),state:opaque(),challenge:b.challenge,until:now()+lifetime,attempts:0}
        sessions.set(s.id,s)
        byStart.set(s.open,s)
        byState.set(s.state,s)
        return send(200,{session:s.id,open:s.open})
      }
      if (pathname === '/v1/exchange') {
        const s = sessions.get(b.session)
        if (!s || s.until <= now() || !s.code || !valid(b.verifier) || !equal(s.challenge,hash(b.verifier))) return fail()
        if (('ticket' in b) === ('pin' in b)) return fail()
        if (!equal(s.ticket,b.ticket) && !equal(s.pin,b.pin)) {
          if (++s.attempts >= 5) forget(s)
          return send(403,{error:'check_code'})
        }
        forget(s) // consume before network I/O, including when the response is lost
        return grant({code:s.code,redirect_uri:callback,code_verifier:b.verifier},send)
      }
      if (pathname === '/v1/refresh' && secret(b.refresh_token)) {
        return grant({grant_type:'refresh_token',refresh_token:b.refresh_token},send)
      }
      return fail()
    } catch { return fail() }
  })
  server.once('close',()=>clearInterval(cleanup))
  return server
}
