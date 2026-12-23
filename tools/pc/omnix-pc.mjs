#!/usr/bin/env node
// OMNIX на компьютере: команды с телефона и задания для Claude Code.
//
// Слушает только подключённые телефоны (ключ у каждого свой) и только в домашней сети.
// Управление — на странице http://127.0.0.1 на этом же ПК: подключить телефон, выбрать права
// Claude Code, отключить телефон.
import crypto from 'node:crypto'
import dgram from 'node:dgram'
import fs from 'node:fs'
import http from 'node:http'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import { spawn } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { Frames, acceptPairing, acceptSession, VERSION } from './link.mjs'
import { ClaudeJobs, MODES } from './claude.mjs'
import * as windows from './windows.mjs'

export const PORT = 47610
const HERE = path.dirname(fileURLToPath(import.meta.url))
const HELLO_TIMEOUT_MS = 8_000
const MAX_SOCKETS = 16

/** Телефон из домашней сети; из интернета на ПК никто не подключается. */
export function isLocalAddress(address) {
  const a = String(address).replace(/^::ffff:/, '')
  return /^(127\.|10\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.)/.test(a) || a === '::1' || /^f[cde]/i.test(a)
}

/** Адреса ПК в домашней сети. У туннеля VPN тоже «домашний» адрес, но без MAC: телефон по нему не попадёт. */
export function homeAddresses(interfaces = os.networkInterfaces()) {
  const all = Object.values(interfaces).flat().filter((a) => a.family === 'IPv4' && !a.internal && isLocalAddress(a.address))
  const real = all.filter((a) => !/^[0:]+$/.test(a.mac))
  const rank = (address) => (address.startsWith('192.168.') ? 0 : address.startsWith('10.') ? 1 : 2)
  return (real.length ? real : all).map((a) => a.address).sort((a, b) => rank(a) - rank(b))
}

/** Настройки ПК: имя, подключённые телефоны, права Claude Code. */
export class Config {
  constructor(file) {
    this.file = file
    let saved = {}
    try { saved = JSON.parse(fs.readFileSync(file, 'utf8')) } catch { /* первый запуск */ }
    this.data = { id: crypto.randomBytes(8).toString('hex'), name: os.hostname(), phones: [], sessions: {}, mode: 'acceptEdits', ...saved }
    if (!(this.data.mode in MODES)) this.data.mode = 'acceptEdits'
    this.save()
  }

  save() {
    fs.mkdirSync(path.dirname(this.file), { recursive: true })
    fs.writeFileSync(this.file, JSON.stringify(this.data, null, 2), { mode: 0o600 })
  }
}

export class PcServer {
  constructor({ config, actions = windows, claude, port = PORT, host = '0.0.0.0' }) {
    this.config = config
    this.actions = actions
    this.port = port
    this.host = host
    this.sockets = new Set()
    this.sessions = new Set()
    this.request = null
    this.pairing = false
    this.claude = claude ?? new ClaudeJobs({ mode: () => config.data.mode, sessions: config.data.sessions, onSession: () => config.save() })
    this.claude.onChange = (job) => this.#broadcast({ event: 'claude', job })
  }

  async listen() {
    this.server = net.createServer((socket) => this.#onSocket(socket))
    await new Promise((resolve, reject) => this.server.once('error', reject).listen(this.port, this.host, resolve))
    this.port = this.server.address().port
    this.udp = dgram.createSocket('udp4')
    this.udp.on('error', () => {})
    this.udp.on('message', (data, from) => {
      if (data.length > 200 || !isLocalAddress(from.address)) return
      let ask
      try { ask = JSON.parse(data.toString('utf8')) } catch { return }
      if (ask?.omnix !== 'pc?') return
      const { id, name } = this.config.data
      this.udp.send(JSON.stringify({ omnix: 'pc', v: VERSION, id, name, port: this.port }), from.port, from.address)
    })
    this.udp.bind(this.port, this.host)
  }

  close() {
    this.udp?.close()
    this.server?.close()
    for (const s of this.sockets) s.destroy()
  }

  async #onSocket(socket) {
    if (!isLocalAddress(socket.remoteAddress) || this.sockets.size >= MAX_SOCKETS) return socket.destroy()
    this.sockets.add(socket)
    socket.setNoDelay(true)
    socket.setKeepAlive(true, 30_000)
    socket.on('close', () => this.sockets.delete(socket))
    const frames = new Frames(socket)
    const slow = setTimeout(() => socket.destroy(), HELLO_TIMEOUT_MS)
    try {
      const hello = await frames.readJson()
      if (hello.t === 'pair') {
        clearTimeout(slow)
        await this.#pair(frames, hello)
        socket.end()
        return
      }
      const phone = this.config.data.phones.find((p) => p.id === hello.phone)
      if (hello.t !== 'hello' || !phone) {
        frames.writeJson({ error: 'UNKNOWN_PHONE' })
        socket.end()
        return
      }
      const session = acceptSession(frames, hello, Buffer.from(phone.key, 'base64'))
      // Первый кадр расшифровался — это правда тот телефон.
      let message = await session.read()
      clearTimeout(slow)
      session.phone = phone
      this.sessions.add(session)
      socket.on('close', () => this.sessions.delete(session))
      phone.seenAt = Date.now()
      for (;;) {
        this.#handle(session, message)
        message = await session.read()
      }
    } catch {
      socket.destroy()
    } finally {
      clearTimeout(slow)
    }
  }

  async #pair(frames, hello) {
    if (!this.pairing || this.request) return frames.writeJson({ error: this.request ? 'BUSY' : 'PAIRING_CLOSED' })
    const { id, name } = this.config.data
    // Место занято до конца сверки: второй телефон не подменит показанный код.
    this.request = { name: '', code: '' }
    try {
      const phone = await acceptPairing(frames, hello, { id, name }, ({ name: from, code, gone }) => new Promise((resolve) => {
        const done = (ok) => { clearTimeout(timer); resolve(ok) }
        const timer = setTimeout(() => done(false), 120_000)
        this.request = { name: from, code, answer: done }
        gone.then((left) => left && done(false))
      }))
      if (phone) {
        this.config.data.phones.push({ ...phone, pairedAt: Date.now() })
        this.config.save()
        this.pairing = false
      }
    } finally {
      this.request = null
    }
  }

  async #handle(session, { id, op, args = {} }) {
    try {
      const run = Object.hasOwn(OPERATIONS, op) ? OPERATIONS[op] : null
      if (!run) throw new windows.ActionError('UNKNOWN', String(op))
      session.write({ id, ok: true, ...(await run(this, args)) })
    } catch (e) {
      session.write({ id, ok: false, error: e.code && typeof e.code === 'string' ? e.code : 'FAILED', message: String(e.message).slice(0, 300) })
    }
  }

  #broadcast(event) {
    for (const s of this.sessions) s.write(event)
  }

  forget(id) {
    this.config.data.phones = this.config.data.phones.filter((p) => p.id !== id)
    this.config.save()
    for (const s of this.sessions) if (s.phone.id === id) s.frames.socket.destroy()
  }
}

const OPERATIONS = {
  info: (pc) => ({ name: pc.config.data.name, system: `${os.type()} ${os.release()}`, uptime: Math.round(os.uptime()), claude: pc.claude.info() }),
  open: (pc, args) => pc.actions.open(args),
  volume: (pc, args) => pc.actions.volume(args),
  media: (pc, args) => pc.actions.media(args),
  power: (pc, args) => pc.actions.power(args),
  screenshot: (pc) => pc.actions.screenshot(),
  clipboard: (pc, args) => pc.actions.clipboard(args),
  'claude.start': (pc, args) => pc.claude.start(args),
  'claude.stop': (pc) => pc.claude.stop(),
  'claude.status': (pc) => pc.claude.info()
}

// ---- страница управления: только с этого ПК и только по секретному адресу

function autostartFile() {
  return path.join(process.env.APPDATA ?? '', 'Microsoft', 'Windows', 'Start Menu', 'Programs', 'Startup', 'OMNIX PC.vbs')
}

function setAutostart(on) {
  if (!on) return fs.rmSync(autostartFile(), { force: true })
  const quote = (s) => `""${s}""`
  fs.writeFileSync(autostartFile(), `CreateObject("WScript.Shell").Run "${quote(process.execPath)} ${quote(path.join(HERE, 'omnix-pc.mjs'))} --quiet", 0, False\r\n`, 'utf16le')
}

export async function startPage(pc, port = 0) {
  const secret = crypto.randomBytes(24).toString('base64url')
  const html = fs.readFileSync(path.join(HERE, 'page.html'), 'utf8')
  const state = () => ({
    name: pc.config.data.name,
    addresses: homeAddresses(),
    pairing: pc.pairing,
    request: pc.request?.code ? { name: pc.request.name, code: pc.request.code } : null,
    phones: pc.config.data.phones.map(({ id, name }) => ({ id, name, online: [...pc.sessions].some((s) => s.phone.id === id) })),
    claude: { ...pc.claude.info(), modes: MODES },
    autostart: process.platform === 'win32' && fs.existsSync(autostartFile())
  })
  const commands = {
    pairing: ({ on }) => { pc.pairing = Boolean(on) },
    answer: ({ ok }) => { pc.request?.answer?.(Boolean(ok)) },
    forget: ({ id }) => { pc.forget(String(id)) },
    mode: ({ mode }) => { if (Object.hasOwn(MODES, mode)) { pc.config.data.mode = mode; pc.config.save() } },
    autostart: ({ on }) => { setAutostart(Boolean(on)) }
  }
  const server = http.createServer((req, res) => {
    const send = (status, type, body) => res.writeHead(status, { 'Content-Type': type, 'Cache-Control': 'no-store', 'X-Frame-Options': 'DENY', 'Referrer-Policy': 'no-referrer' }).end(body)
    const url = new URL(req.url, 'http://127.0.0.1')
    if (req.headers.host !== `127.0.0.1:${server.address().port}`) return send(403, 'text/plain', 'forbidden')
    if (req.method === 'GET' && url.pathname === `/${secret}`) return send(200, 'text/html; charset=utf-8', html)
    // Заголовок чужая страница поставить не может, секретного адреса она не знает.
    if (req.headers['x-omnix'] !== secret) return send(404, 'text/plain', 'not found')
    if (req.method === 'GET' && url.pathname === '/state') return send(200, 'application/json', JSON.stringify(state()))
    if (req.method !== 'POST') return send(405, 'text/plain', '')
    let body = ''
    req.on('data', (d) => { body += d; if (body.length > 2000) req.destroy() })
    req.on('end', () => {
      try {
        const command = Object.hasOwn(commands, url.pathname.slice(1)) ? commands[url.pathname.slice(1)] : null
        if (!command) return send(404, 'text/plain', '')
        command(JSON.parse(body || '{}'))
        send(200, 'application/json', JSON.stringify(state()))
      } catch (e) {
        send(500, 'text/plain', e.message)
      }
    })
  })
  await new Promise((resolve, reject) => server.once('error', reject).listen(port, '127.0.0.1', resolve))
  return { url: `http://127.0.0.1:${server.address().port}/${secret}`, server }
}

const openBrowser = (url) => spawn('rundll32.exe', ['url.dll,FileProtocolHandler', url], { windowsHide: true, detached: true, stdio: 'ignore' }).unref()

async function main() {
  const dir = path.join(process.env.APPDATA ?? os.homedir(), 'OMNIX')
  const pageFile = path.join(dir, 'pc-page.txt')
  const quiet = process.argv.includes('--quiet')
  const pc = new PcServer({ config: new Config(path.join(dir, 'pc.json')) })
  try {
    await pc.listen()
  } catch (e) {
    if (e.code !== 'EADDRINUSE') throw e
    // Уже запущен (например, вместе с Windows): просто открываем его страницу.
    if (!quiet && fs.existsSync(pageFile)) openBrowser(fs.readFileSync(pageFile, 'utf8'))
    console.log('OMNIX на компьютере уже работает.')
    return
  }
  const page = await startPage(pc)
  fs.writeFileSync(pageFile, page.url, { mode: 0o600 })
  pc.pairing = pc.config.data.phones.length === 0
  console.log(`OMNIX на компьютере работает.\nСтраница управления: ${page.url}\nЧтобы закончить, закройте это окно.`)
  if (!quiet) openBrowser(page.url)
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) await main()
