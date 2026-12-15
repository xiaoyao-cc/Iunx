import http from 'node:http'
import { createHash, createHmac } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { readFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { Preview } from './dsh-preview.mjs'

// Reverse proxy for the desktop DSH web host. The phone on the same private
// network opens the gateway directly; the gateway signs the desktop's browser
// session so the phone never sees a login link.
const css = new URL('./dsh-ui/mobile.css', import.meta.url)
const js = new URL('./dsh-ui/mobile.js', import.meta.url)
const forbiddenHeaders = ['connection', 'proxy-connection', 'keep-alive', 'proxy-authenticate', 'proxy-authorization', 'te', 'trailer', 'transfer-encoding', 'upgrade']
const indexAssets = '<link rel="stylesheet" href="/_phone/mobile.css"><script defer src="/_phone/mobile.js"></script>'
const requiresLogin = () => process.env.IUNX_AUTH === 'dsh'

export function dshOrigin(input) {
  const u = new URL(input)
  if (u.protocol !== 'http:' || !['127.0.0.1', 'localhost', '[::1]'].includes(u.hostname) || u.username || u.password || u.pathname !== '/' || u.search || u.hash) throw Error('DSH 地址必须是本机的 HTTP 网页入口。')
  return u.origin
}

function cleanHeaders(headers) {
  const result = { ...headers }
  for (const key of [...forbiddenHeaders, ...(headers.connection || '').toLowerCase().split(',').map(s => s.trim())]) delete result[key]
  return result
}

function privateAddress(address) {
  const value = String(address || '').replace(/^::ffff:/, '')
  if (value === '127.0.0.1' || value === '::1') return true
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(value)
  if (!m) return false
  const [a, b] = [Number(m[1]), Number(m[2])]
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
}

// Loopback and private LAN only, with Host/Origin checks that block DNS rebinding.
export function trusted(req) {
  const port = req.socket.localPort
  const host = req.headers.host || ''
  const lanHost = /^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$/.exec(host)
  const hostOk = ['127.0.0.1:' + port, 'localhost:' + port].includes(host) ||
    (lanHost && Number(lanHost[2]) === port && privateAddress(lanHost[1]))
  const remote = String(req.socket.remoteAddress || '').replace(/^::ffff:/, '')
  const remoteOk = remote === '127.0.0.1' || remote === '::1' || privateAddress(remote)
  return hostOk && remoteOk && (!req.headers.origin || req.headers.origin === 'http://' + host) && req.headers['sec-fetch-site'] !== 'cross-site'
}

function safePath(value) {
  return typeof value === 'string' && value.startsWith('/') && !value.startsWith('//') && !/[\\\r\n]/.test(value)
}

async function shortBody(stream, limit) {
  const chunks = []
  let total = 0
  for await (const chunk of stream) {
    total += chunk.length
    if (total > limit) throw Error('响应超过限制。')
    chunks.push(chunk)
  }
  return Buffer.concat(chunks)
}

// The desktop Host keeps its signing key in ~/.dsh/.credentials.yaml. Minting the
// same cookie the official login issues lets the phone act as that local browser.
let sessionSecret
function readSessionSecret() {
  sessionSecret ??= (() => {
    const file = path.join(process.env.DSH_HOME || path.join(os.homedir(), '.dsh'), '.credentials.yaml')
    const yaml = readFileSync(file, 'utf8')
    const at = yaml.indexOf('client-connection/browser-session')
    if (at < 0) throw Error('credentials 里找不到 client-connection/browser-session 记录')
    const match = yaml.slice(at).match(/secret:\s*([A-Za-z0-9_-]+)/)
    if (!match) throw Error('browser-session 记录里没有 secret')
    return match[1]
  })()
  return sessionSecret
}

// Minted per request: the host rejects an expired cookie, so a cached one stops working a day later.
function sessionCookie(authority) {
  const secret = Buffer.from(readSessionSecret(), 'base64url')
  const now = Date.now()
  // The host rejects a cookie whose lifetime exceeds its cookieMaxAgeDays (30 by default).
  const payload = { version: 1, authority, issuedAt: now, expiresAt: now + 86400000 }
  const body = Buffer.from(JSON.stringify(payload), 'utf8').toString('base64url')
  const signature = createHmac('sha256', secret).update(body).digest().toString('base64url')
  const value = 'v1.' + body + '.' + signature
  // Stock DSH names the cookie after sha256("host:port"). The local dsh-purge build strips the
  // port so one cookie survives port changes. Send both names; the host reads only the one it knows.
  const names = [...new Set([authority, authority.replace(/:\d+$/, '')])]
  const header = names.map(name => 'dsh-auth-' + createHash('sha256').update(name).digest().toString('base64url')).join('=' + value + '; ') + '=' + value
  return header
}

function forwardHeaders(req, authority) {
  const headers = cleanHeaders(req.headers)
  for (const key of ['forwarded', 'x-forwarded-host', 'x-forwarded-for', 'x-forwarded-proto', 'host', 'origin', 'cookie']) delete headers[key]
  headers.host = authority
  if (req.headers.origin) headers.origin = 'http://' + authority
  // DSH 0.3 issues a separate cookie for approved devices and QR logins.
  // Keep the phone's identity on HTTP requests and the multiplexed WebSocket.
  const own = (req.headers.cookie || '').split(';').map(s => s.trim()).filter(s => /^dsh-(?:auth|remote)-[\w-]+=/.test(s))
  if (own.length) headers.cookie = own.join('; ')
  else if (!requiresLogin()) {
    try { headers.cookie = sessionCookie(authority) } catch {}
  }
  return headers
}

function page(res, code, title, text, login = false) {
  res.writeHead(code, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer',
    'content-security-policy': "default-src 'none'; style-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'" })
  res.end('<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">' +
    '<title>Iunx</title><link rel="stylesheet" href="/_phone/mobile.css"><body class="phone-entry"><header><b>DeepSeek Harness</b></header>' +
    '<main><h1>' + title + '</h1><p>' + text + '</p>' + (login ?
      '<form method="post" action="/_phone/login"><label for="login-url">DSH 网页登录链接</label><input id="login-url" type="password" name="url" required autocomplete="off" spellcheck="false"><button>登录 DSH</button></form>' :
      '<a class="phone-retry" href="/">重试</a>') + '</main></body></html>')
}
const unavailable = res => page(res, 503, '等待电脑上的 DSH', '打开电脑上的 DeepSeek Harness 后，点重试。')
const loginPage = (res, failed = false) => page(res, failed ? 401 : 200, failed ? '登录链接未被 DSH 接受' : '登录电脑上的 DSH',
  '粘贴这台 DSH 启动时提供的完整网页登录链接。登录后可直接打开原会话。', true)

export class DshWeb {
  #configured
  #lookup
  #last
  #preview
  #expires = 0
  constructor(origin = process.env.DSH_WEB_ORIGIN || null) {
    if (process.env.IUNX_AUTH && !requiresLogin()) throw Error('IUNX_AUTH 只支持 dsh。使用默认免登录模式时请移除此变量。')
    if (origin) this.#configured = dshOrigin(origin)
  }
  async origin() {
    if (this.#configured) return this.#configured
    if (!this.#lookup || Date.now() >= this.#expires) {
      this.#expires = Date.now() + 60000
      this.#lookup = discover().then(origin => { this.#last = origin; return origin }, error => {
        // Looking can fail for a moment on a busy machine. The host that answered a minute ago is worth another try.
        if (!this.#last) { this.#expires = 0; throw error }
        this.#expires = Date.now() + 2000
        return this.#last
      })
    }
    return this.#lookup
  }
  // The preview browser loads the DSH page through this gateway, so it gets the same signed session as the phone.
  async #previewer(port) {
    try { await this.origin() } catch { return null }
    this.#preview ??= new Preview()
    return [this.#preview, 'http://127.0.0.1:' + port + '/']
  }
  async handle(req, res) {
    if (!trusted(req) || !safePath(req.url)) { res.writeHead(403); return res.end() }
    const u = new URL(req.url, 'http://localhost')
    if (u.pathname === '/_phone/mobile.css' || u.pathname === '/_phone/mobile.js') {
      if (req.method !== 'GET') { res.writeHead(405); return res.end() }
      const style = u.pathname.endsWith('.css')
      try {
        const data = await readFile(style ? css : js)
        res.writeHead(200, { 'content-type': style ? 'text/css; charset=utf-8' : 'text/javascript; charset=utf-8', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff' })
        return res.end(data)
      } catch { return unavailable(res) }
    }
    if (u.pathname === '/_phone/preview' || u.pathname === '/_phone/stream') {
      if (req.method !== 'GET') { res.writeHead(405); return res.end() }
      // The native device list has no WebView cookies. Never expose a cover before DSH sign-in.
      const live = process.env.IUNX_PREVIEW === '0' || requiresLogin() ? null : await this.#previewer(req.socket.localPort)
      // 503 while DSH is down or the live cover is switched off; the phone asks again.
      if (!live) { res.writeHead(503, { 'cache-control': 'no-store', 'retry-after': '1' }); return res.end() }
      if (u.pathname === '/_phone/stream') {
        res.writeHead(200, { 'content-type': 'multipart/x-mixed-replace; boundary=frame', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff' })
        return live[0].watch(live[1], res)
      }
      // 503 until the headless browser has taken its first screenshot; the phone asks again.
      const frame = await live[0].frame(live[1])
      if (!frame) { res.writeHead(503, { 'cache-control': 'no-store', 'retry-after': '1' }); return res.end() }
      res.writeHead(200, { 'content-type': 'image/jpeg', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff' })
      return res.end(frame)
    }
    if (u.pathname === '/_phone/login') {
      if (req.method !== 'POST' || req.headers.origin !== 'http://' + req.headers.host ||
          req.headers['content-type']?.split(';')[0] !== 'application/x-www-form-urlencoded') { res.writeHead(403); return res.end() }
      try {
        const form = new URLSearchParams((await shortBody(req, 8192)).toString('utf8'))
        const cookies = await this.#exchange(req, form.get('url'))
        res.writeHead(303, { location: '/', 'cache-control': 'no-store', ...(cookies.length ? { 'set-cookie': cookies } : {}) })
        return res.end()
      } catch { return loginPage(res, true) }
    }
    let target
    try { target = await this.origin() } catch { return unavailable(res) }
    const authority = new URL(target).host
    // Only a phone gets the mobile bar and styles; the preview browser asks for the page as the desktop shows it.
    const index = req.method === 'GET' && !req.headers['x-dsh-preview'] && ['/', '/index.html'].includes(u.pathname) &&
      u.searchParams.get('login') !== 'qr'
    const headers = forwardHeaders(req, authority)
    if (index) {
      headers['accept-encoding'] = 'identity'
      delete headers['if-none-match']; delete headers['if-modified-since']
    }
    const web = http.request(target + req.url, { method: req.method, headers }, async incoming => {
      const h = cleanHeaders(incoming.headers)
      const html = /^text\/html\b/i.test(h['content-type'] || '')
      // A 0.3 login page is a complete HTML document with its own CSP and pairing client.
      // Keep the 401 status for the login client's fetch and HEAD checks.
      if (index && incoming.statusCode === 401 && !html && !u.searchParams.has('token')) {
        incoming.resume()
        return loginPage(res)
      }
      try {
        if (index && incoming.statusCode === 200 && html && !h['content-encoding']) {
          const content = (await shortBody(incoming, 4 * 1024 * 1024)).toString('utf8')
          const body = content.replace(/<\/head>/i, indexAssets + '</head>')
          delete h.etag; delete h['last-modified']; h['content-length'] = Buffer.byteLength(body); h['cache-control'] = 'no-store'
          res.writeHead(200, h); return res.end(body)
        }
        res.writeHead(incoming.statusCode, h)
        incoming.on('error', () => res.destroy())
        incoming.pipe(res)
      } catch { if (res.headersSent) res.destroy(); else unavailable(res) }
    })
    // A request the phone gave up on, as it does on every reload, says nothing about the host. Only a failure of
    // the gateway's own does, and then the host has to be looked for again.
    web.on('error', () => {
      if (res.destroyed) return
      this.#expires = 0
      if (res.headersSent) res.destroy(); else unavailable(res)
    })
    res.on('close', () => { if (!res.writableEnded) web.destroy() })
    req.on('error', () => web.destroy())
    req.pipe(web)
  }
  // Fallback for a host that does not accept the minted session: redeem the
  // launch-token link once and hand the resulting cookie to the phone.
  async #exchange(req, link) {
    const target = await this.origin()
    let url
    try { url = new URL(link) } catch { throw Error('无效的登录链接。') }
    const token = url.searchParams.get('token')
    if (url.protocol !== 'http:' || url.port !== new URL(target).port || url.pathname !== '/' || url.username || url.password || url.hash || !token || token.length > 1024) throw Error('需要当前 DSH 的网页登录链接。')
    const headers = forwardHeaders(req, new URL(target).host)
    for (const key of ['content-length', 'content-type']) delete headers[key]
    return new Promise((resolve, reject) => {
      const web = http.get(target + '/?' + new URLSearchParams({ token }), { headers, timeout: 4000 }, response => {
        const cookies = response.headers['set-cookie'] || []
        response.resume()
        if (![302, 303].includes(response.statusCode) || !cookies.some(cookie => /^dsh-auth-[\w-]+=[^;]+/.test(cookie))) reject(Error('DSH 未接受登录链接。'))
        else resolve(cookies)
      })
      web.on('timeout', () => web.destroy())
      web.on('error', () => reject(Error('DSH 登录服务不可达。')))
    })
  }
  async upgrade(req, socket, head) {
    if (!trusted(req) || !safePath(req.url) || req.headers.origin !== 'http://' + req.headers.host ||
        req.headers.upgrade?.toLowerCase() !== 'websocket' || new URL(req.url, 'http://localhost').pathname !== '/api/remote.mux') {
      socket.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n'); return
    }
    let target
    try { target = await this.origin() } catch { socket.destroy(); return }
    const authority = new URL(target).host
    const headers = { ...forwardHeaders(req, authority), connection: 'Upgrade', upgrade: 'websocket' }
    const web = http.request(target + req.url, { headers })
    socket.on('error', () => web.destroy())
    web.on('upgrade', (incoming, upstream, extra) => {
      const lines = ['HTTP/1.1 101 Switching Protocols', 'Connection: Upgrade', 'Upgrade: websocket']
      for (const [name, value] of Object.entries(incoming.headers)) {
        if (name.startsWith('sec-websocket-')) lines.push(name + ': ' + value)
      }
      socket.write(lines.join('\r\n') + '\r\n\r\n')
      if (extra.length) socket.write(extra)
      if (head.length) upstream.write(head)
      const end = () => { upstream.destroy(); socket.destroy() }
      upstream.on('error', end); upstream.on('close', end); socket.on('error', end); socket.on('close', end)
      // An upgraded socket is half-open: a peer FIN emits only 'end', and the pipe then ends the far side.
      // Drop each one once either of its sides is done, or the connection to the host would linger.
      for (const stream of [upstream, socket]) {
        stream.on('end', () => stream.destroy())
        stream.on('finish', () => stream.destroy())
      }
      upstream.pipe(socket).pipe(upstream)
    })
    web.on('response', response => { response.resume(); socket.end('HTTP/1.1 ' + response.statusCode + ' Refused\r\nConnection: close\r\n\r\n') })
    web.on('error', () => {
      if (socket.destroyed) return
      this.#expires = 0
      socket.destroy()
    })
    socket.once('close', () => web.destroy())
    web.end()
  }
}

async function discover() {
  if (process.platform !== 'win32') throw Error('请配置 DSH_WEB_ORIGIN。')
  const { execFile } = await import('node:child_process')
  const { promisify } = await import('node:util')
  const run = promisify(execFile)
  const options = { windowsHide: true, timeout: 5000, maxBuffer: 4 * 1024 * 1024 }
  const [processes, sockets] = await Promise.all([
    run('tasklist.exe', ['/FI', 'IMAGENAME eq DeepSeek Harness.exe', '/FO', 'CSV', '/NH'], options),
    run('netstat.exe', ['-ano', '-p', 'tcp'], options),
  ])
  const pids = new Set(Array.from(processes.stdout.matchAll(/^"DeepSeek Harness\.exe","(\d+)"/gim), match => match[1]))
  const origins = new Set()
  for (const match of sockets.stdout.matchAll(/^\s*TCP\s+127\.0\.0\.1:(\d+)\s+0\.0\.0\.0:0\s+\S+\s+(\d+)\s*$/gim)) {
    if (pids.has(match[2])) origins.add('http://127.0.0.1:' + match[1])
  }
  const candidates = await Promise.all([...origins].map(async origin => {
    try {
      const res = await fetch(origin + '/manifest.webmanifest', { redirect: 'error', signal: AbortSignal.timeout(1400) })
      if (!res.ok || !/json/i.test(res.headers.get('content-type') || '')) { await res.body?.cancel(); return null }
      const manifest = JSON.parse((await shortBody(res.body, 65536)).toString('utf8'))
      return manifest.short_name === 'DSH' || manifest.name === 'DeepSeek Harness' ? origin : null
    } catch { return null }
  }))
  const matches = candidates.filter(Boolean)
  if (matches.length !== 1) throw Error('无法确定唯一的 DSH 网页服务。')
  return matches[0]
}
