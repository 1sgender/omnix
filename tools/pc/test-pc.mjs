// ПК для проверки телефонной стороны (PcLinkTest): настоящий протокол, действия понарошку.
// Подключение подтверждает сам, печатает порт и показанный код.
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { ActionError } from './windows.mjs'
import { Config, PcServer } from './omnix-pc.mjs'

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'omnix-test-pc-'))
process.on('exit', () => fs.rmSync(dir, { recursive: true, force: true }))
const job = { id: 'j1', project: 'site', prompt: 'почини тесты', state: 'running', step: 'edit:app.js', text: '' }
const claude = {
  job: null,
  info() { return { available: true, projects: ['site', 'omnix-fix-list'], mode: 'plan', job: this.job } },
  start({ prompt, project, fresh }) {
    if (project === 'нет') throw new ActionError('NO_PROJECT', project)
    this.job = { ...job, prompt, project: project ?? 'site' }
    setTimeout(() => { this.job = { ...this.job, step: 'run:npm test' }; this.onChange(this.job) }, 60)
    setTimeout(() => { this.job = { ...this.job, state: 'done', step: '', text: `Готово, ${fresh ? 'заново' : 'продолжил'}` }; this.onChange(this.job) }, 120)
    return { job: this.job }
  }
}
const actions = {
  volume: async (args) => ({ level: args.level ?? 40, muted: args.mute === true }),
  open: async ({ target }) => { if (target === 'фотошоп') throw new ActionError('NOT_FOUND', target); return { opened: target } },
  screenshot: async () => ({ jpeg: 'x'.repeat(3_000_000) })
}
const pc = new PcServer({ config: new Config(path.join(dir, 'pc.json')), actions, claude, port: 0, host: '127.0.0.1' })
await pc.listen()
pc.pairing = process.argv[2] !== 'closed'
setInterval(() => {
  if (!pc.request?.answer) return
  console.log(`code ${pc.request.code} ${pc.request.name}`)
  pc.request.answer(true)
}, 20)
console.log(`port ${pc.port} ${pc.config.data.id}`)
process.stdin.on('data', (line) => {
  if (String(line).trim() === 'forget') { pc.forget(pc.config.data.phones[0].id); console.log('forgotten') }
}).on('end', () => process.exit(0))
