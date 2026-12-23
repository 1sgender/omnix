// node --test tools/pc
import assert from 'node:assert/strict'
import dgram from 'node:dgram'
import { once } from 'node:events'
import fs from 'node:fs'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import { after, before, test } from 'node:test'
import { Frames, openSession, requestPairing } from './link.mjs'
import { Config, PcServer, homeAddresses, isLocalAddress, startPage } from './omnix-pc.mjs'
import { ClaudeJobs, pickProject, trustedProjects } from './claude.mjs'
import { findApp, webAddress } from './windows.mjs'

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'omnix-pc-'))
const calls = []
const actions = { volume: async (a) => { calls.push(a); return { level: 30, muted: false } }, open: async () => { throw Object.assign(new Error('Фотошоп'), { code: 'NOT_FOUND' }) } }
let pc
let page
let phone

const connect = () => new Promise((resolve, reject) => {
  const socket = net.connect(pc.port, '127.0.0.1', () => resolve(new Frames(socket)))
  socket.on('error', reject)
})
const until = async (check) => { for (let i = 0; i < 200; i++) { const v = check(); if (v) return v; await new Promise((r) => setTimeout(r, 10)) } throw new Error('timeout') }
const ask = (route, body) => fetch(new URL(route, page.url), { method: body ? 'POST' : 'GET', body: body && JSON.stringify(body), headers: { 'x-omnix': page.url.split('/').pop() } })

before(async () => {
  // Вместо Claude Code — маленькая программа с таким же выводом.
  const fake = path.join(dir, 'fake.mjs')
  fs.writeFileSync(fake, `
    let prompt = ''; for await (const c of process.stdin) prompt += c
    const say = (o) => console.log(JSON.stringify(o))
    if (process.argv.includes('gone')) { console.error('No conversation found with session ID: gone'); process.exit(1) }
    say({ type: 'assistant', message: { content: [{ type: 'tool_use', name: 'Edit', input: { file_path: '/x/app.js' } }] } })
    if (prompt === 'вход') { say({ type: 'result', result: 'Failed to authenticate: OAuth session expired and could not be refreshed', session_id: 's2', is_error: true }); process.exit(1) }
    if (prompt === 'долго') await new Promise((r) => setTimeout(r, 60000))
    say({ type: 'result', result: 'Готово: ' + prompt + (process.argv.includes('--resume') ? ' (продолжение)' : ''), session_id: 's1', is_error: prompt === 'ошибка' })`)
  const launcher = path.join(dir, process.platform === 'win32' ? 'claude.cmd' : 'claude')
  fs.writeFileSync(launcher, process.platform === 'win32' ? `@"${process.execPath}" "${fake}" %*\r\n` : `#!/bin/sh\nexec "${process.execPath}" "${fake}" "$@"\n`, { mode: 0o755 })
  const claude = new ClaudeJobs({ bin: launcher, projects: () => [{ name: 'site', dir }], sessions: { [dir]: 'gone' } })
  pc = new PcServer({ config: new Config(path.join(dir, 'pc.json')), actions, claude, port: 0, host: '127.0.0.1' })
  await pc.listen()
  page = await startPage(pc)
})
after(() => { pc.close(); page.server.close(); fs.rmSync(dir, { recursive: true, force: true }) })

test('a phone cannot pair until the PC allows it', async () => {
  await assert.rejects(requestPairing(await connect(), 'S24', () => true), /PAIRING_CLOSED/)
})

test('pairing shows the same code on both sides and needs both answers', async () => {
  await ask('/pairing', { on: true })
  let code
  const pairing = requestPairing(await connect(), 'S24 Ultra', async (c) => { code = c; return true })
  const request = await until(() => pc.request?.code && pc.request)
  await until(() => code)
  assert.equal(request.code, code)
  assert.equal(request.name, 'S24 Ultra')
  assert.equal(pc.config.data.phones.length, 0)
  await ask('/answer', { ok: true })
  phone = await pairing
  assert.equal(phone.pcId, pc.config.data.id)
  assert.equal(pc.pairing, false, 'после подключения новых телефонов не ждём')
})

test('rejecting on the PC pairs nobody', async () => {
  await ask('/pairing', { on: true })
  // Отказ приходит раньше, чем вернётся ответ страницы: ждать его начинаем сразу.
  const refused = assert.rejects(requestPairing(await connect(), 'Чужой', async () => true))
  await until(() => pc.request?.code)
  await ask('/answer', { ok: false })
  await refused
  assert.equal(pc.config.data.phones.length, 1)
  await ask('/pairing', { on: false })
})

const session = async () => openSession(await connect(), phone.phoneId, Buffer.from(phone.key, 'base64'))

test('commands run and errors come back with a code', async () => {
  const s = await session()
  s.write({ id: 1, op: 'volume', args: { level: 30 } })
  assert.deepEqual(await s.read(), { id: 1, ok: true, level: 30, muted: false })
  assert.deepEqual(calls, [{ level: 30 }])
  s.write({ id: 2, op: 'open', args: { target: 'фотошоп' } })
  assert.equal((await s.read()).error, 'NOT_FOUND')
  s.write({ id: 3, op: 'constructor' })
  assert.equal((await s.read()).ok, false)
  s.frames.socket.destroy()
})

test('a wrong key and an unknown phone get nothing', async () => {
  const bad = await openSession(await connect(), phone.phoneId, Buffer.alloc(32, 7))
  bad.write({ id: 1, op: 'volume', args: { level: 99 } })
  await assert.rejects(bad.read())
  await assert.rejects(openSession(await connect(), 'nobody', Buffer.alloc(32)), /UNKNOWN_PHONE/)
  assert.equal(calls.length, 1)
})

test('a recorded command cannot be replayed', async () => {
  const raw = []
  const frames = await connect()
  const write = frames.write.bind(frames)
  frames.write = (p) => { raw.push(p); write(p) }
  const s = await openSession(frames, phone.phoneId, Buffer.from(phone.key, 'base64'))
  s.write({ id: 1, op: 'volume', args: { level: 30 } })
  await s.read()
  const before = calls.length
  const again = await connect()
  again.write(raw[0])
  await again.read()
  again.limit = 1e6
  again.write(raw[1])
  await assert.rejects(again.read())
  assert.equal(calls.length, before)
})

test('Claude Code job: steps, result, own conversation, failure, stop', async () => {
  const s = await session()
  const finished = async () => { for (;;) { const m = await s.read(); if (m.event === 'claude' && m.job.state !== 'running') return m.job } }
  s.write({ id: 1, op: 'claude.start', args: { prompt: 'почини тесты', project: 'сайт' } })
  assert.equal((await s.read()).error, 'NO_PROJECT')
  s.write({ id: 2, op: 'claude.start', args: { prompt: 'почини тесты', project: 'Site' } })
  let job = await finished()
  assert.equal(job.state, 'done')
  assert.equal(job.text, 'Готово: почини тесты', 'удалённый разговор начинается заново')
  s.write({ id: 3, op: 'claude.start', args: { prompt: 'ещё' } })
  job = await finished()
  assert.equal(job.text, 'Готово: ещё (продолжение)')
  s.write({ id: 4, op: 'claude.start', args: { prompt: 'ошибка' } })
  assert.equal((await finished()).state, 'failed')
  assert.equal(job.reason, undefined)
  s.write({ id: 7, op: 'claude.start', args: { prompt: 'вход' } })
  assert.equal((await finished()).reason, 'LOGIN')
  s.write({ id: 5, op: 'claude.start', args: { prompt: 'долго' } })
  await until(() => pc.claude.job?.step === 'edit:app.js')
  const closed = once(pc.claude.child, 'close')
  s.write({ id: 6, op: 'claude.stop' })
  assert.equal((await finished()).state, 'stopped')
  await closed
  s.frames.socket.destroy()
})

test('the phone finds the PC on the network', async () => {
  const udp = dgram.createSocket('udp4')
  const reply = await new Promise((resolve) => { udp.on('message', (m) => resolve(JSON.parse(m))); udp.send(JSON.stringify({ omnix: 'pc?' }), pc.port, '127.0.0.1') })
  udp.close()
  assert.equal(reply.id, pc.config.data.id)
  assert.equal(reply.port, pc.port)
})

test('the control page answers only to its own address', async () => {
  const base = new URL(page.url).origin
  assert.equal((await fetch(page.url)).status, 200)
  assert.equal((await fetch(base + '/')).status, 404)
  assert.equal((await fetch(base + '/state')).status, 404)
  assert.equal((await fetch(base + '/answer', { method: 'POST', body: '{"ok":true}' })).status, 404)
  assert.equal((await ask('/mode', { mode: 'bypassPermissions' })).status, 200)
  assert.equal(pc.config.data.mode, 'bypassPermissions')
  await ask('/mode', { mode: 'anything' })
  assert.equal(pc.config.data.mode, 'bypassPermissions')
})

test('disconnecting a phone closes it at once', async () => {
  const s = await session()
  s.write({ id: 1, op: 'info' })
  assert.equal((await s.read()).ok, true)
  await ask('/forget', { id: phone.phoneId })
  await assert.rejects(s.read())
  await assert.rejects(session(), /UNKNOWN_PHONE/)
})

test('programs are found by the way people say them', () => {
  const apps = ['Google Chrome', 'Telegram Desktop', 'Word', 'WordPad', 'Adobe Photoshop 2025', 'Visual Studio Code', 'Notepad++', 'Блокнот'].map((Name) => ({ Name, AppID: Name }))
  const name = (s) => findApp(apps, s)?.Name
  assert.equal(name('хром'), 'Google Chrome')
  assert.equal(name('Телеграм'), 'Telegram Desktop')
  assert.equal(name('ворд'), 'Word')
  assert.equal(name('фотошоп'), 'Adobe Photoshop 2025')
  assert.equal(name('блокнот'), 'Блокнот')
  assert.equal(name('автокад'), undefined)
})

test('only web addresses are opened as sites', () => {
  assert.equal(webAddress('youtube.com'), 'https://youtube.com/')
  assert.equal(webAddress('https://omnix.tm/a?b=1'), 'https://omnix.tm/a?b=1')
  for (const bad of ['file:///C:/secret.txt', 'javascript:alert(1)', 'C:\\Windows\\System32\\calc.exe', 'хром', 'calc.exe /c']) assert.equal(webAddress(bad), null, bad)
})

test('only home network addresses may connect', () => {
  for (const ok of ['192.168.1.5', '::ffff:10.0.0.2', '172.20.1.1', '127.0.0.1']) assert.ok(isLocalAddress(ok), ok)
  for (const bad of ['8.8.8.8', '172.32.0.1', '::ffff:93.184.216.34', '192.169.1.1']) assert.ok(!isLocalAddress(bad), bad)
})

test('the address of a VPN tunnel is not offered', () => {
  const ip = (address, mac) => ({ family: 'IPv4', internal: false, address, mac })
  assert.deepEqual(homeAddresses({ vpn: [ip('172.19.0.1', '00:00:00:00:00:00')], lan: [ip('10.0.0.4', 'aa:bb:cc:dd:ee:01')], wifi: [ip('192.168.1.121', 'aa:bb:cc:dd:ee:02')] }), ['192.168.1.121', '10.0.0.4'])
})

test('projects are the folders trusted in Claude Code', () => {
  const file = path.join(dir, 'claude.json')
  const scratch = path.join(dir, 'scratch-2026-12-01-32f498')
  for (const d of [path.join(dir, 'omnix app'), scratch]) fs.mkdirSync(d, { recursive: true })
  fs.writeFileSync(file, JSON.stringify({ projects: { [path.join(dir, 'omnix app')]: { hasTrustDialogAccepted: true }, [dir]: {}, [scratch]: { hasTrustDialogAccepted: true }, [path.join(dir, 'нет')]: { hasTrustDialogAccepted: true } } }))
  const projects = trustedProjects(file)
  assert.deepEqual(projects.map((p) => p.name), ['omnix app'])
  assert.equal(pickProject(projects, 'Omnix')?.name, 'omnix app')
  assert.equal(pickProject(projects, 'другой'), null)
})
