// Действия на ПК с Windows. Данные из телефона в PowerShell попадают только через переменные
// окружения: текст команды постоянный, подставить в него ничего нельзя.
import { spawn } from 'node:child_process'

export class ActionError extends Error {
  constructor(code, message) {
    super(message)
    this.code = code
  }
}

function run(file, args, { env = {}, timeout = 15_000 } = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(file, args, { windowsHide: true, env: { ...process.env, ...env } })
    const out = []
    const err = []
    const timer = setTimeout(() => child.kill(), timeout)
    child.stdout.on('data', (d) => out.push(d))
    child.stderr.on('data', (d) => err.push(d))
    child.on('error', (e) => { clearTimeout(timer); reject(e) })
    child.on('close', (status) => {
      clearTimeout(timer)
      const text = Buffer.concat(out).toString('utf8').trim()
      if (status === 0) resolve(text)
      else reject(new ActionError('FAILED', Buffer.concat(err).toString('utf8').trim().split('\n')[0] || `exit ${status}`))
    })
  })
}

function powershell(script, env, timeout) {
  const full = "$ErrorActionPreference='Stop'; $ProgressPreference='SilentlyContinue'; [Console]::OutputEncoding=[Text.Encoding]::UTF8\n" + script
  const encoded = Buffer.from(full, 'utf16le').toString('base64')
  return run('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', encoded], { env, timeout })
}

const VOLUME = `
Add-Type -TypeDefinition @'
using System; using System.Runtime.InteropServices;
[Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IVol { int a(); int b(); int c(); int d(); int SetLevel(float l, Guid g); int e(); int GetLevel(out float l); int f(); int h(); int i(); int j(); int SetMute([MarshalAs(UnmanagedType.Bool)] bool m, Guid g); int GetMute(out bool m); }
[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IDev { int Activate(ref Guid id, int ctx, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); }
[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IEnum { int a(); int GetDefault(int flow, int role, out IDev d); }
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class Enumerator {}
public static class Sound {
  static IVol V() { IDev d; Marshal.ThrowExceptionForHR(((IEnum)(new Enumerator())).GetDefault(0, 1, out d)); Guid id = typeof(IVol).GUID; object o; Marshal.ThrowExceptionForHR(d.Activate(ref id, 23, IntPtr.Zero, out o)); return (IVol)o; }
  public static int Level { get { float l; V().GetLevel(out l); return (int)Math.Round(l * 100); } set { V().SetLevel(Math.Max(0, Math.Min(100, value)) / 100f, Guid.Empty); } }
  public static bool Mute { get { bool m; V().GetMute(out m); return m; } set { V().SetMute(value, Guid.Empty); } }
}
'@
if ($env:OMNIX_LEVEL) { [Sound]::Level = [int]$env:OMNIX_LEVEL; [Sound]::Mute = $false }
if ($env:OMNIX_DELTA) { [Sound]::Level = [Sound]::Level + [int]$env:OMNIX_DELTA; [Sound]::Mute = $false }
if ($env:OMNIX_MUTE) { [Sound]::Mute = ($env:OMNIX_MUTE -eq '1') }
"$([Sound]::Level) $([Sound]::Mute)"`

export async function volume({ level, delta, mute }) {
  const env = {}
  if (Number.isFinite(level)) env.OMNIX_LEVEL = String(Math.round(level))
  else if (Number.isFinite(delta)) env.OMNIX_DELTA = String(Math.round(delta))
  if (typeof mute === 'boolean') env.OMNIX_MUTE = mute ? '1' : '0'
  const [now, muted] = (await powershell(VOLUME, env)).split(' ')
  return { level: Number(now), muted: muted === 'True' }
}

const MEDIA_KEYS = { play: 0xb3, next: 0xb0, previous: 0xb1, stop: 0xb2 }

export async function media({ action }) {
  const key = MEDIA_KEYS[action]
  if (!key) throw new ActionError('BAD_REQUEST', 'unknown media action')
  await powershell(
    `Add-Type -Name K -Namespace O -MemberDefinition '[DllImport("user32.dll")] public static extern void keybd_event(byte k, byte s, uint f, UIntPtr e);'
     [O.K]::keybd_event([byte]$env:OMNIX_KEY,0,0,[UIntPtr]::Zero); [O.K]::keybd_event([byte]$env:OMNIX_KEY,0,2,[UIntPtr]::Zero)`,
    { OMNIX_KEY: String(key) }
  )
  return {}
}

export async function power({ action }) {
  switch (action) {
    case 'lock': await run('rundll32.exe', ['user32.dll,LockWorkStation']); return {}
    case 'sleep':
      // Ответ телефону должен уйти раньше, чем ПК уснёт.
      setTimeout(() => powershell("Add-Type -AssemblyName System.Windows.Forms; [void][Windows.Forms.Application]::SetSuspendState('Suspend',$false,$false)").catch(() => {}), 1500)
      return {}
    // Минута на передумать: «отмени выключение».
    case 'shutdown': await run('shutdown.exe', ['/s', '/t', '60']); return { seconds: 60 }
    case 'restart': await run('shutdown.exe', ['/r', '/t', '60']); return { seconds: 60 }
    case 'cancel': await run('shutdown.exe', ['/a']); return {}
    default: throw new ActionError('BAD_REQUEST', 'unknown power action')
  }
}

export async function screenshot() {
  const image = await powershell(`
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type -Name D -Namespace O -MemberDefinition '[DllImport("user32.dll")] public static extern bool SetProcessDPIAware();'
[void][O.D]::SetProcessDPIAware()
$b=[Windows.Forms.Screen]::PrimaryScreen.Bounds
$shot=New-Object Drawing.Bitmap $b.Width,$b.Height
$g=[Drawing.Graphics]::FromImage($shot); $g.CopyFromScreen($b.Location,[Drawing.Point]::Empty,$b.Size)
$w=[Math]::Min(1600,$b.Width); $h=[int]($b.Height*$w/$b.Width)
$small=New-Object Drawing.Bitmap $shot,$w,$h
$codec=[Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' }
$p=New-Object Drawing.Imaging.EncoderParameters 1; $p.Param[0]=New-Object Drawing.Imaging.EncoderParameter ([Drawing.Imaging.Encoder]::Quality),72L
$m=New-Object IO.MemoryStream; $small.Save($m,$codec,$p); [Convert]::ToBase64String($m.ToArray())`, {}, 25_000)
  return { jpeg: image }
}

export async function clipboard({ text }) {
  if (typeof text !== 'string' || !text || text.length > 20_000) throw new ActionError('BAD_REQUEST', 'text expected')
  await powershell('Set-Clipboard -Value $env:OMNIX_TEXT', { OMNIX_TEXT: text })
  return {}
}

// ---- «открой …»: сайты и программы из меню «Пуск»

/** Как называют программы вслух и как они называются в меню «Пуск». */
const SPOKEN = {
  'хром': 'google chrome', 'гугл хром': 'google chrome', 'браузер': 'google chrome|microsoft edge|mozilla firefox|яндекс',
  'телеграм': 'telegram', 'тг': 'telegram', 'телега': 'telegram', 'ватсап': 'whatsapp', 'вотсап': 'whatsapp',
  'блокнот': 'notepad|блокнот', 'калькулятор': 'calculator|калькулятор', 'проводник': 'file explorer|проводник',
  'фотошоп': 'photoshop', 'премьер': 'premiere', 'афтер эффектс': 'after effects', 'капкат': 'capcut', 'кап кут': 'capcut',
  'ворд': 'word', 'эксель': 'excel', 'поверпоинт': 'powerpoint', 'пауэрпоинт': 'powerpoint', 'настройки': 'settings|параметры',
  'спотифай': 'spotify', 'стим': 'steam', 'дискорд': 'discord', 'обс': 'obs studio', 'клод': 'claude', 'зум': 'zoom',
  'вс код': 'visual studio code', 'вижуал студио код': 'visual studio code', 'курсор': 'cursor', 'терминал': 'terminal|терминал|powershell'
}
const LETTERS = { а: 'a', б: 'b', в: 'v', г: 'g', д: 'd', е: 'e', ё: 'e', ж: 'zh', з: 'z', и: 'i', й: 'y', к: 'k', л: 'l', м: 'm', н: 'n', о: 'o', п: 'p', р: 'r', с: 's', т: 't', у: 'u', ф: 'f', х: 'h', ц: 'c', ч: 'ch', ш: 'sh', щ: 'sch', ъ: '', ы: 'y', ь: '', э: 'e', ю: 'yu', я: 'ya' }
const plain = (s) => s.toLowerCase().replace(/ё/g, 'е').replace(/[^\p{L}\p{N}]+/gu, ' ').trim()
const latin = (s) => [...s].map((c) => LETTERS[c] ?? c).join('')

/** Программа из [apps], которую имели в виду; null — такой нет. */
export function findApp(apps, spoken) {
  const wanted = plain(spoken)
  if (!wanted) return null
  const names = (SPOKEN[wanted] ?? wanted).split('|')
  names.push(latin(wanted))
  const list = apps.map((app) => ({ app, name: plain(app.Name) }))
  for (const test of [(n, w) => n === w, (n, w) => n.startsWith(w), (n, w) => ` ${n} `.includes(` ${w} `), (n, w) => w.length > 3 && n.includes(w)]) {
    for (const name of names) {
      // Короче имя — ближе к просьбе: «Word», а не «Wordpad Help».
      const hit = list.filter((x) => name && test(x.name, name)).sort((a, b) => a.name.length - b.name.length)[0]
      if (hit) return hit.app
    }
  }
  return null
}

let startApps = null
async function installedApps() {
  if (!startApps) {
    const json = await powershell('Get-StartApps | Select-Object Name,AppID | ConvertTo-Json -Compress', {}, 25_000)
    startApps = [].concat(JSON.parse(json || '[]')).filter((a) => a?.Name && a?.AppID && !/uninstall|удалить/i.test(a.Name))
  }
  return startApps
}

/** Только обычные адреса сайтов: file:, javascript: и прочее не открываются. */
export function webAddress(target) {
  const text = target.trim()
  const url = /^https?:\/\//i.test(text) ? text : /^[\w-]+(\.[\w-]+)*\.[a-z]{2,}(\/\S*)?$/i.test(text) ? `https://${text}` : null
  if (!url) return null
  try { return new URL(url).href } catch { return null }
}

export async function open({ target }) {
  if (typeof target !== 'string' || !target.trim() || target.length > 500) throw new ActionError('BAD_REQUEST', 'target expected')
  const url = webAddress(target)
  if (url) {
    await run('rundll32.exe', ['url.dll,FileProtocolHandler', url])
    return { opened: new URL(url).host }
  }
  const app = findApp(await installedApps(), target)
  if (!app) throw new ActionError('NOT_FOUND', target.trim())
  // explorer возвращает 1 и при удачном запуске.
  await run('explorer.exe', [`shell:AppsFolder\\${app.AppID}`]).catch((e) => { if (!/^exit 1$/.test(e.message)) throw e })
  return { opened: app.Name }
}
