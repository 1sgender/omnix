// Задания для Claude Code: запускаются на ПК обычной командой `claude -p` в папке проекта.
// Телефон присылает только текст задания и имя проекта; папки и права выбираются на ПК.
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { ActionError } from './windows.mjs'

/** Что Claude Code может делать без вопросов: ответить на них с телефона нельзя. */
export const MODES = {
  plan: 'Только смотреть и советовать',
  acceptEdits: 'Менять файлы проекта',
  bypassPermissions: 'Полный доступ, включая команды'
}

export function findClaude() {
  const home = os.homedir()
  const names = process.platform === 'win32' ? ['claude.exe', 'claude.cmd'] : ['claude']
  const dirs = [path.join(home, '.local', 'bin'), ...(process.env.PATH ?? '').split(path.delimiter), path.join(process.env.APPDATA ?? home, 'npm')]
  for (const dir of dirs) for (const name of names) {
    const file = path.join(dir, name)
    if (dir && fs.existsSync(file)) return file
  }
  return null
}

/** Папки, которым человек уже доверил Claude Code на этом ПК, — и только они. */
export function trustedProjects(file = path.join(os.homedir(), '.claude.json')) {
  let known
  try { known = JSON.parse(fs.readFileSync(file, 'utf8')).projects ?? {} } catch { return [] }
  const seen = new Set()
  return Object.entries(known)
    .filter(([dir, info]) => info?.hasTrustDialogAccepted && path.resolve(dir) !== path.resolve(os.homedir()))
    .map(([dir]) => path.resolve(dir))
    .filter((dir) => !seen.has(dir.toLowerCase()) && seen.add(dir.toLowerCase()) && fs.existsSync(dir))
    // Временные папки разговоров без проекта: в списке они только мешают.
    .filter((dir) => !/^scratch-\d{4}-\d\d-\d\d-/.test(path.basename(dir)))
    .map((dir) => ({ name: path.basename(dir), dir, used: fs.statSync(dir).mtimeMs }))
    .sort((a, b) => b.used - a.used)
}

const words = (s) => String(s).toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim()

export function pickProject(projects, name) {
  if (!name) return projects[0] ?? null
  const w = words(name)
  return projects.find((p) => words(p.name) === w) ?? projects.find((p) => words(p.name).startsWith(w)) ?? projects.find((p) => words(p.name).includes(w)) ?? null
}

/** Одно задание за раз: второе одновременно правило бы те же файлы. */
export class ClaudeJobs {
  constructor({ bin = findClaude(), projects = trustedProjects, mode = () => 'acceptEdits', sessions = {}, onSession = () => {}, onChange = () => {} } = {}) {
    Object.assign(this, { bin, projects, mode, sessions, onSession, onChange })
    this.job = null
    this.child = null
  }

  info() {
    return { available: Boolean(this.bin), projects: this.projects().slice(0, 30).map((p) => p.name), mode: this.mode(), job: this.job }
  }

  start({ prompt, project, fresh }) {
    if (!this.bin) throw new ActionError('NO_CLAUDE', 'Claude Code is not installed')
    if (this.child) throw new ActionError('BUSY', this.job.prompt.slice(0, 80))
    if (typeof prompt !== 'string' || !prompt.trim() || prompt.length > 20_000) throw new ActionError('BAD_REQUEST', 'prompt expected')
    const chosen = pickProject(this.projects(), project ?? this.job?.project)
    if (!chosen) throw new ActionError('NO_PROJECT', project ?? '')
    const args = ['-p', '--output-format', 'stream-json', '--verbose', '--permission-mode', this.mode()]
    // Свой разговор на каждый проект: продолжать чужой (открытый в приложении на ПК) нельзя,
    // две программы писали бы в одну историю.
    const previous = fresh ? null : this.sessions[chosen.dir]
    if (previous) args.push('--resume', previous)
    // Если ПК сам запущен из Claude Code, вложенный запуск не должен считать себя его частью.
    const env = Object.fromEntries(Object.entries(process.env).filter(([k]) => !/^CLAUDE(CODE|_CODE_)/.test(k)))
    const cmd = this.bin.endsWith('.cmd')
    const child = spawn(cmd ? `"${this.bin}"` : this.bin, args, { cwd: chosen.dir, env, windowsHide: true, shell: cmd })
    const job = { id: Date.now().toString(36), project: chosen.name, prompt: prompt.trim(), state: 'running', step: '', text: '', startedAt: Date.now(), finishedAt: null }
    this.job = job
    this.child = child
    let tail = ''
    let errors = ''
    child.stdout.setEncoding('utf8').on('data', (chunk) => {
      const lines = (tail + chunk).split('\n')
      tail = lines.pop()
      for (const line of lines) this.#onLine(job, line, chosen.dir)
    })
    child.stderr.setEncoding('utf8').on('data', (chunk) => { errors = (errors + chunk).slice(-2000) })
    child.on('error', (e) => { errors = e.message; this.#finish(job, 'failed', e.message) })
    child.on('close', (status) => {
      if (tail) this.#onLine(job, tail, chosen.dir)
      // Прошлый разговор удалён — та же просьба новым разговором.
      if (status !== 0 && previous && /no conversation found/i.test(errors + job.text) && job.state === 'running') {
        this.child = null
        this.start({ prompt, project: chosen.name, fresh: true })
        return
      }
      this.#finish(job, status === 0 ? 'done' : 'failed', job.text || errors.trim().split('\n').pop())
    })
    child.stdin.on('error', () => {})
    child.stdin.end(prompt)
    this.onChange(job)
    return { job }
  }

  #onLine(job, line, dir) {
    let event
    try { event = JSON.parse(line) } catch { return }
    if (event.type === 'assistant') {
      for (const part of event.message?.content ?? []) {
        if (part.type === 'text' && part.text.trim()) job.text = part.text.trim()
        if (part.type === 'tool_use') job.step = describe(part)
      }
      this.onChange(job)
    } else if (event.type === 'result') {
      if (/^[\w-]+$/.test(event.session_id ?? '') && !event.is_error) {
        this.sessions[dir] = event.session_id
        this.onSession()
      }
      if (typeof event.result === 'string' && event.result.trim()) job.text = event.result.trim()
      if (event.is_error) job.failed = true
    }
  }

  #finish(job, state, text) {
    if (job.state !== 'running') return
    job.state = job.failed ? 'failed' : state
    delete job.failed
    job.text = (text ?? '').slice(0, 60_000)
    // Вход в аккаунт истекает; войти может только человек за компьютером.
    if (job.state === 'failed' && /failed to authenticate|oauth (session|token)|please run \/login|not logged in|invalid api key/i.test(job.text)) job.reason = 'LOGIN'
    job.step = ''
    job.finishedAt = Date.now()
    if (this.job === job) this.child = null
    this.onChange(job)
  }

  stop() {
    if (!this.child) throw new ActionError('NOT_RUNNING', '')
    const { job, child } = this
    this.#finish(job, 'stopped', job.text)
    // На Windows kill не трогает дочерние процессы (сборки, серверы), которые запустил Claude Code.
    if (process.platform === 'win32') spawn('taskkill.exe', ['/pid', String(child.pid), '/t', '/f'], { windowsHide: true })
    else child.kill('SIGTERM')
    return { job }
  }
}

/** «Правит app.js», «Выполняет: npm test» — одной строкой, без содержимого файлов. */
function describe({ name, input = {} }) {
  const file = input.file_path ? path.basename(input.file_path) : ''
  if (/^(Edit|Write|NotebookEdit)$/.test(name)) return `edit:${file}`
  if (name === 'Read') return `read:${file}`
  if (/^(Bash|PowerShell)$/.test(name)) return `run:${String(input.description ?? input.command ?? '').slice(0, 80)}`
  if (/^(Grep|Glob|WebSearch|WebFetch)$/.test(name)) return `search:${String(input.pattern ?? input.query ?? input.url ?? '').slice(0, 80)}`
  return `other:${name}`
}
