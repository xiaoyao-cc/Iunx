import http from 'node:http'
import { isIPv4 } from 'node:net'
import path from 'node:path'
import { spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import { pathToFileURL } from 'node:url'
import { DshWeb } from './dsh-web.mjs'

// Phone gateway for the desktop DSH web host. One port serves the whole DSH page,
// its assets, API requests and WebSocket. The phone adds "computer-ip:port" once.
const port = () => Number(process.env.IUNX_PORT || 8765)

export function startMobileServer() {
  const phone = process.env.IUNX_PHONE_IP
  if (phone && !isIPv4(phone)) throw Error('IUNX_PHONE_IP 需要填写手机的 IPv4 地址。')
  const web = new DshWeb()
  const server = http.createServer((req, res) => {
    if (req.url === '/_phone/health') {
      res.writeHead(200, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' })
      return res.end(JSON.stringify({ service: 'iunx' }))
    }
    return web.handle(req, res)
  })
  // Optional single-phone access. Keep loopback for the local preview browser.
  if (phone) server.on('connection', socket => {
    if (socket.remoteAddress !== phone && socket.remoteAddress !== socket.localAddress) socket.destroy()
  })
  server.on('upgrade', web.upgrade.bind(web))
  server.once('error', e => { console.error('Iunx 手机服务启动失败：' + e.message); process.exitCode = 1 })
  server.listen(port(), '0.0.0.0', () => {
    console.log('Iunx 手机服务已启动，手机 App 里填 电脑IP:' + server.address().port)
    if (phone) console.log('仅允许本机和手机 ' + phone + ' 连接。')
  })
  const stop = () => { server.close(); server.closeAllConnections() }
  process.once('SIGINT', stop)
  process.once('SIGTERM', stop)
  return server
}

// IUNX_MODE=spawn starts a separate "web" profile instead of attaching to
// the desktop's host. Its sessions are separate from the desktop's.
async function startSeparateWebProfile() {
  const binary = process.env.DSH_BIN || path.join(process.env.LOCALAPPDATA, 'Programs', 'DeepSeek Harness', 'resources',
    'app', 'dsh', 'node_modules', '@deepseek-ai', 'dsh', 'lib', 'bin.js')
  const child = spawn(process.execPath, [binary, '--profile', process.env.IUNX_PROFILE || 'web', '--host', '127.0.0.1',
    '--port', process.env.IUNX_BACKEND_PORT || '0', '--no-open'], {
    windowsHide: true, stdio: ['ignore', 'pipe', 'ignore'], cwd: process.env.IUNX_CWD || process.cwd(),
  })
  const stop = () => child.kill()
  process.once('SIGINT', stop); process.once('SIGTERM', stop)
  process.env.DSH_WEB_ORIGIN = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(Error('DSH Web 启动超时。')), 60000)
    const fail = () => { clearTimeout(timer); reject(Error('DSH Web 未能启动。')) }
    child.once('error', fail); child.once('exit', fail)
    createInterface({ input: child.stdout }).on('line', line => {
      const match = /^dsh web:\s+(http:\/\/127\.0\.0\.1:\d+)\//.exec(line)
      if (match) { clearTimeout(timer); resolve(match[1]) }
    })
  })
  const server = startMobileServer()
  child.once('exit', () => { server.closeAllConnections(); server.close() })
  server.once('close', stop)
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  if (process.env.IUNX_MODE === 'spawn') startSeparateWebProfile().catch(e => { console.error(e.message); process.exitCode = 1 })
  else startMobileServer()
}
