import { spawn } from 'node:child_process'
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs'
import { mkdir } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'

// A live picture of the DSH page for the phone's computer list. A headless browser keeps the page open through
// this gateway, in the desktop layout, and is captured again whenever the page changes while any phone is looking.
// It shows the session the desktop app is on, and does not depend on the desktop's own window, which stops
// painting as soon as it is minimised.
const PACE = 100 // ms: how often the page is looked at for a change while someone is watching
const INTERVAL = 2000 // ms: the fewest between two screenshots taken for a phone that asks one by one
const HEARTBEAT = 2000 // ms: a still page is repeated that often, to show the stream is alive
const IDLE = 60000 // ms: without a watcher or a request for this long, the browser is closed
const SHOT = { // 5:3 like the cover on the phone, so nothing has to be cropped
  format: 'jpeg', quality: 72, optimizeForSpeed: true, clip: { x: 0, y: 0, width: 1280, height: 768, scale: 0.5 } }
const VIEW = { width: 1280, height: 768 }
const pause = ms => new Promise(resolve => setTimeout(resolve, ms))

// Each browser remembers its own current session, so the preview has to be told which one the desktop is showing.
// The desktop app writes it into its browser storage, a leveldb where this key is followed by the session id.
const CURRENT = /dsh\.sessions\.current[\s\S]{1,8}?\{"sessionId":"(session-[0-9a-f-]{8,64})"\}/g

/** The session the desktop app is showing, or null when its storage cannot be read. */
export function desktopSession(profile = process.env.DSH_DESKTOP_PROFILE ||
    path.join(process.env.APPDATA || '', '@deepseek-ai', 'dsh-desktop')) {
  const dir = path.join(profile, 'Local Storage', 'leveldb')
  let names
  try { names = readdirSync(dir).filter(name => /\.(log|ldb)$/.test(name)) } catch { return null }
  // The newest file holds the newest record: a log is appended to, a table keeps a key's newest version first.
  const age = name => statSync(path.join(dir, name)).mtimeMs
  names.sort((a, b) => age(b) - age(a))
  for (const name of names) {
    const ids = [...readFileSync(path.join(dir, name)).toString('latin1').matchAll(CURRENT)].map(match => match[1])
    if (ids.length) return name.endsWith('.log') ? ids.at(-1) : ids[0]
  }
  return null
}

// Runs before any of DSH's own code on every load: names the session to show, and counts changes to the page,
// which is how the gateway knows when another screenshot is worth taking.
const onPage = record => `(() => {
  try { localStorage.setItem('dsh.sessions.current', ${record}) } catch {}
  window.__dshChanges = 0
  new MutationObserver(() => { window.__dshChanges++ }).observe(document, { subtree: true, childList: true, characterData: true, attributes: true })
})()`

// DSH shows its user notice ("我已知晓并继续") to a browser it has not seen before, which hides the whole page.
// Only a dialog made of exactly one checkbox and one button is touched, so nothing else is ever clicked.
const openDialog = `[...document.querySelectorAll('[role="dialog"],[role="alertdialog"]')].find(d => d.getClientRects().length)`
const tick = `(() => { const dialog = ${openDialog}; if (!dialog) return false
  const box = dialog.querySelector('input[type=checkbox]')
  if (!box || dialog.querySelectorAll('button').length !== 1) return false
  if (!box.checked) box.click()
  return true })()`
const proceed = `(() => { const dialog = ${openDialog}; if (!dialog) return
  const button = dialog.querySelector('button')
  if (button && !button.disabled) button.click() })()`

// What the preview page is showing: DSH's own interface or the notice in front of it, one of the gateway's own
// pages, or nothing settled yet.
const SHOWN = `(() => {
  if (document.querySelector('[data-composer-input], [role="dialog"] input[type=checkbox], [role="alertdialog"] input[type=checkbox]')) return 'ready'
  return document.body.classList.contains('phone-entry') ? 'entry' : 'loading'
})()`

function findBrowser() {
  const roots = [process.env['ProgramFiles(x86)'], process.env.ProgramFiles, process.env.LOCALAPPDATA].filter(Boolean)
  for (const root of roots) {
    for (const file of ['Microsoft\\Edge\\Application\\msedge.exe', 'Google\\Chrome\\Application\\chrome.exe']) {
      const full = path.win32.join(root, file)
      if (existsSync(full)) return full
    }
  }
  return null
}

// The DevTools protocol over Chrome's pipe: null-terminated JSON, written to the browser on descriptor 3 and read
// back on 4. Unlike a port it needs no startup handshake, and the browser exits by itself once this process is gone.
class DevTools {
  constructor(child) {
    this.output = child.stdio[3]
    this.last = 0
    this.waiting = new Map()
    this.listeners = new Map()
    child.stdio[4].setEncoding('utf8')
    let pending = ''
    child.stdio[4].on('data', chunk => {
      pending += chunk
      for (let end; (end = pending.indexOf('\0')) !== -1;) {
        const message = pending.slice(0, end)
        pending = pending.slice(end + 1)
        if (message) this.receive(JSON.parse(message))
      }
    })
    child.stdio[4].on('end', () => this.drop(Error('DevTools 连接已断开。')))
  }
  receive(message) {
    const reply = this.waiting.get(message.id)
    if (reply) {
      this.waiting.delete(message.id)
      clearTimeout(reply.timer)
      if (message.error) reply.reject(Error(message.error.message))
      else reply.resolve(message.result)
    }
    for (const listener of this.listeners.get(message.method) || []) listener(message.params)
  }
  send(method, params = {}, sessionId) {
    const id = ++this.last
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { this.waiting.delete(id); reject(Error('DevTools 没有响应。')) }, 15000)
      this.waiting.set(id, { resolve, reject, timer })
      this.output.write(JSON.stringify({ id, method, params, sessionId }) + '\0')
    })
  }
  event(method) {
    return new Promise(resolve => this.listeners.set(method, [...this.listeners.get(method) || [], params => {
      this.listeners.delete(method)
      resolve(params)
    }]))
  }
  drop(error) {
    for (const reply of this.waiting.values()) { clearTimeout(reply.timer); reply.reject(error) }
    this.waiting.clear()
  }
  close() {
    this.drop(Error('DevTools 连接已断开。'))
    this.output.end()
  }
}

export class Preview {
  #tools
  #session
  #child
  #script
  #target
  #opening
  #frame
  #changes
  #booted = 0
  #looked = 0 // when the notice was last looked for
  #idle
  #clock
  #timer
  #complaint
  #watchers = new Set()
  #busy = false

  /** One screenshot for a phone that asks now and then. Null until the browser has produced one. */
  async frame(url) {
    this.#keep()
    if (!this.#tools) { this.#launch(url); return null }
    if (this.#opening || this.#busy || (this.#frame && Date.now() - this.#frame.at < INTERVAL)) return this.#frame?.data ?? null
    try {
      await this.#accept()
      await this.#capture()
      return this.#frame.data
    } catch (error) { this.#warn(error.message); this.#close(); return null }
  }

  /**
   * Streams every new frame to one response, the way a slow live video plays, until the response closes.
   * Each part is a JPEG, so a phone only has to read one length and then that many bytes.
   */
  watch(url, response) {
    this.#watchers.add(response)
    response.on('close', () => {
      if (!this.#watchers.delete(response) || this.#watchers.size) return
      this.#halt()
      this.#keep()
    })
    if (this.#frame) this.#send(response, this.#frame.data)
    else response.flushHeaders()
    this.#keep()
    // Start the browser if it is not there yet, and the capture loop if nobody had been watching.
    if (!this.#tools) this.#launch(url)
    else this.#start()
  }

  #launch(url) {
    this.#opening ??= this.#open(url).then(() => { this.#opening = null }, error => { this.#warn(error.message); this.#close() })
  }

  #warn(message) {
    if (this.#complaint === message) return
    this.#complaint = message
    console.error('DSH 预览不可用：' + message)
  }

  async #open(url) {
    const target = desktopSession()
    if (!target) throw Error('读不到桌面 DSH 当前打开的会话。')
    const browser = findBrowser()
    if (!browser) throw Error('电脑上没有找到 Edge 或 Chrome。')
    // One profile for good, so the notice is answered once.
    const profile = path.join(process.env.IUNX_PREVIEW_DIR || os.tmpdir(), 'iunx-preview')
    await mkdir(profile, { recursive: true })
    this.#child = spawn(browser, ['--headless=new', '--remote-debugging-pipe', `--user-data-dir=${profile}`,
      `--window-size=${VIEW.width},${VIEW.height}`, '--no-first-run', '--no-default-browser-check', '--disable-extensions', 'about:blank'],
      { windowsHide: true, stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'] })
    // Only the browser that is still the current one takes the preview down when it goes away.
    const child = this.#child
    child.once('exit', () => { if (this.#child === child) this.#close() })
    this.#tools = new DevTools(child)
    const { targetId } = await this.#tools.send('Target.createTarget', { url: 'about:blank' })
    this.#session = (await this.#tools.send('Target.attachToTarget', { targetId, flatten: true })).sessionId
    await this.#tools.send('Emulation.setDeviceMetricsOverride', { ...VIEW, deviceScaleFactor: 1, mobile: false }, this.#session)
    // The gateway leaves a page that announces itself out of the phone layout: no mobile bar, no phone styles.
    await this.#tools.send('Network.setExtraHTTPHeaders', { headers: { 'x-dsh-preview': '1' } }, this.#session)
    await this.#tools.send('Page.enable', {}, this.#session)
    await this.#boot(target, true, url)
    this.#keep()
    if (this.#watchers.size) this.#start()
  }

  /**
   * Loads the page on one session, or reloads it onto another. The session is written before any of DSH's own
   * code runs, because that is where DSH looks for the session to restore.
   */
  async #boot(target, first, url) {
    if (this.#script) await this.#tools.send('Page.removeScriptToEvaluateOnNewDocument', { identifier: this.#script }, this.#session)
    this.#script = (await this.#tools.send('Page.addScriptToEvaluateOnNewDocument', {
      source: onPage(JSON.stringify(JSON.stringify({ sessionId: target }))) }, this.#session)).identifier
    const loaded = this.#tools.event('Page.loadEventFired')
    await this.#tools.send(first ? 'Page.navigate' : 'Page.reload', first ? { url } : {}, this.#session)
    // Without this the first screenshot is a blank page.
    await Promise.race([loaded, new Promise((_, reject) => setTimeout(() => reject(Error('DSH 页面加载超时。')), 15000))])
    await this.#settled()
    this.#target = target
    this.#frame = null
    this.#changes = undefined
    this.#booted = Date.now()
  }

  /**
   * Waits until DSH's own interface is on the page. The gateway answers with one of its own pages when it cannot
   * reach the host for a moment, which is no picture of anything, so then the page is simply loaded again.
   */
  async #settled() {
    const shown = () => this.#tools.send('Runtime.evaluate', { expression: SHOWN, returnByValue: true }, this.#session)
      .then(reply => reply.result.value, () => 'loading')
    for (let attempt = 0; ; attempt++) {
      for (let waited = 0; waited < 40; waited++) {
        const state = await shown()
        if (state === 'ready') return
        if (state === 'entry') break
        await pause(250)
      }
      if (attempt === 3) throw Error('DSH 页面没有加载出来。')
      await pause(1000)
      const loaded = this.#tools.event('Page.loadEventFired')
      await this.#tools.send('Page.reload', {}, this.#session)
      await Promise.race([loaded, new Promise((_, reject) => setTimeout(() => reject(Error('DSH 页面加载超时。')), 15000))])
    }
  }

  // While the browser is up: follow the desktop to another session and answer the notice.
  async #tick() {
    if (!this.#tools || this.#opening || this.#busy) return
    this.#busy = true
    try {
      const target = desktopSession()
      if (target && target !== this.#target) await this.#boot(target, false)
    } catch (error) { this.#warn(error.message); this.#close() } finally { this.#busy = false }
  }

  #start() {
    this.#timer ??= setInterval(() => { this.#pump().catch(() => {}) }, PACE).unref()
    this.#pump().catch(() => {})
  }

  #halt() {
    clearInterval(this.#timer)
    this.#timer = null
  }

  // Ten times a second while someone is watching: capture the page if it has changed since the last capture.
  async #pump() {
    if (!this.#tools || this.#opening || this.#busy) return
    this.#busy = true
    try {
      // Only a brand-new profile gets the notice, and only moments after the page first appears.
      if (Date.now() - this.#booted < 30000 && Date.now() - this.#looked >= 500) {
        this.#looked = Date.now()
        await this.#accept()
      }
      const { result } = await this.#tools.send('Runtime.evaluate', { expression: 'window.__dshChanges', returnByValue: true }, this.#session)
      if (result.value === this.#changes) return
      this.#changes = result.value
      await this.#capture()
    } catch (error) { this.#warn(error.message); this.#close() } finally { this.#busy = false }
  }

  async #capture() {
    const { data } = await this.#tools.send('Page.captureScreenshot', SHOT, this.#session)
    this.#complaint = null
    this.#frame = { data: Buffer.from(data, 'base64'), at: Date.now() }
    this.#push(this.#frame.data)
  }

  #push(data) {
    for (const watcher of this.#watchers) this.#send(watcher, data)
  }

  /** One part of the stream to one phone. */
  #send(response, data) {
    // A phone that has fallen behind misses frames rather than delaying the ones after them.
    if (response.destroyed || response.writableNeedDrain || response.writableLength > 1 << 20) return
    response.write(`--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${data.length}\r\n\r\n`)
    response.write(data)
    response.write('\r\n')
  }

  // The checkbox only enables the button after a render, so the two clicks are two steps.
  async #accept() {
    const evaluate = (expression, value) => this.#tools.send('Runtime.evaluate', { expression, returnByValue: value }, this.#session)
    if (!(await evaluate(tick, true)).result.value) return
    await pause(300)
    await evaluate(proceed)
    await pause(300)
  }

  // The browser stays up while someone is watching or has just asked; a minute later it is closed.
  #keep() {
    clearTimeout(this.#idle)
    // An open stream is a viewer, even when the desktop image has not changed.
    if (!this.#watchers.size) this.#idle = setTimeout(() => this.#close(), IDLE).unref()
    this.#clock ??= setInterval(() => {
      // A still page paints nothing, so the last picture is repeated to show the stream is alive. It also keeps
      // a phone waiting through the moment the page is being moved to another session.
      if (this.#watchers.size && this.#frame && Date.now() - this.#frame.at >= HEARTBEAT) this.#push(this.#frame.data)
      this.#tick().catch(() => {})
    }, HEARTBEAT).unref()
  }

  #close() {
    clearTimeout(this.#idle)
    clearInterval(this.#clock)
    clearInterval(this.#timer)
    this.#clock = this.#timer = null
    for (const watcher of this.#watchers) watcher.end()
    this.#watchers.clear()
    const tools = this.#tools, child = this.#child
    this.#tools = this.#session = this.#child = this.#script = this.#target = this.#opening = this.#frame = null
    this.#busy = false
    tools?.close()
    child?.kill()
  }
}
