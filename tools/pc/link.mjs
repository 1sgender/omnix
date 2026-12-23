// Связь телефона с ПК: кадры, шифрование, подключение нового телефона.
//
// Кадр — 4 байта длины (big endian) и содержимое. Первые кадры открытые, дальше всё шифруется
// AES-256-GCM; номер кадра служит одноразовым числом, ключи свои у каждого соединения и
// направления. Подключение нового телефона — как сопряжение Bluetooth со сверкой кода:
// обмен ключами P-256, причём ПК сначала присылает отпечаток своего ключа (commit), поэтому
// подменить ключ посередине и подогнать шестизначный код нельзя.
import crypto from 'node:crypto'

export const VERSION = 1
const MAX_OPEN_FRAME = 4096
const MAX_FRAME = 8 * 1024 * 1024

const sha256 = (...parts) => {
  const h = crypto.createHash('sha256')
  for (const p of parts) h.update(p)
  return h.digest()
}
const hkdf = (key, salt, info) => Buffer.from(crypto.hkdfSync('sha256', key, salt, Buffer.from(info), 32))
const b64 = (buf) => Buffer.from(buf).toString('base64')
const un64 = (text, length) => {
  const buf = Buffer.from(String(text ?? ''), 'base64')
  if (length && buf.length !== length) throw new Error('bad field length')
  return buf
}

/** Кадры поверх TCP-сокета: чтение по одному, запись целиком. */
export class Frames {
  constructor(socket) {
    this.socket = socket
    this.buffer = Buffer.alloc(0)
    this.waiting = []
    this.ready = []
    this.limit = MAX_OPEN_FRAME
    this.error = null
    socket.on('data', (chunk) => this.#onData(chunk))
    socket.on('error', (e) => this.#fail(e))
    socket.on('close', () => this.#fail(new Error('closed')))
  }

  #onData(chunk) {
    this.buffer = Buffer.concat([this.buffer, chunk])
    while (this.buffer.length >= 4) {
      const size = this.buffer.readUInt32BE(0)
      if (size > this.limit) {
        this.#fail(new Error('frame too large'))
        this.socket.destroy()
        return
      }
      if (this.buffer.length < 4 + size) return
      const frame = this.buffer.subarray(4, 4 + size)
      this.buffer = this.buffer.subarray(4 + size)
      const next = this.waiting.shift()
      if (next) next.resolve(frame)
      else this.ready.push(frame)
    }
  }

  #fail(error) {
    if (this.error) return
    this.error = error
    for (const w of this.waiting.splice(0)) w.reject(error)
  }

  read() {
    const frame = this.ready.shift()
    if (frame) return Promise.resolve(frame)
    if (this.error) return Promise.reject(this.error)
    return new Promise((resolve, reject) => this.waiting.push({ resolve, reject }))
  }

  write(payload) {
    if (this.socket.destroyed) return
    const head = Buffer.alloc(4)
    head.writeUInt32BE(payload.length)
    this.socket.write(Buffer.concat([head, payload]))
  }

  async readJson() {
    return JSON.parse((await this.read()).toString('utf8'))
  }

  writeJson(value) {
    this.write(Buffer.from(JSON.stringify(value), 'utf8'))
  }
}

/** Шифр одного направления: ключ и счётчик кадров. */
class Cipher {
  constructor(key) {
    this.key = key
    this.counter = 0n
  }

  #nonce() {
    const nonce = Buffer.alloc(12)
    nonce.writeBigUInt64BE(this.counter++, 4)
    return nonce
  }

  seal(plain) {
    const c = crypto.createCipheriv('aes-256-gcm', this.key, this.#nonce())
    return Buffer.concat([c.update(plain), c.final(), c.getAuthTag()])
  }

  open(sealed) {
    if (sealed.length < 16) throw new Error('short frame')
    const d = crypto.createDecipheriv('aes-256-gcm', this.key, this.#nonce())
    d.setAuthTag(sealed.subarray(sealed.length - 16))
    return Buffer.concat([d.update(sealed.subarray(0, sealed.length - 16)), d.final()])
  }
}

/** Зашифрованное соединение. Чужой ключ обнаруживается на первом же кадре. */
export class Session {
  constructor(frames, key, salt, server) {
    const c2s = new Cipher(hkdf(key, salt, 'omnix-pc c2s'))
    const s2c = new Cipher(hkdf(key, salt, 'omnix-pc s2c'))
    this.frames = frames
    this.incoming = server ? c2s : s2c
    this.outgoing = server ? s2c : c2s
    frames.limit = MAX_FRAME
  }

  async read() {
    return JSON.parse(this.incoming.open(await this.frames.read()).toString('utf8'))
  }

  write(value) {
    this.frames.write(this.outgoing.seal(Buffer.from(JSON.stringify(value), 'utf8')))
  }
}

/** ПК отвечает на приветствие уже подключённого телефона. */
export function acceptSession(frames, hello, key) {
  const phoneNonce = un64(hello.nonce, 16)
  const pcNonce = crypto.randomBytes(16)
  frames.writeJson({ v: VERSION, nonce: b64(pcNonce) })
  return new Session(frames, key, Buffer.concat([phoneNonce, pcNonce]), true)
}

/** Сторона телефона — для проверок и для второго компьютера. */
export async function openSession(frames, phoneId, key) {
  const phoneNonce = crypto.randomBytes(16)
  frames.writeJson({ v: VERSION, t: 'hello', phone: phoneId, nonce: b64(phoneNonce) })
  const reply = await frames.readJson()
  if (reply.error) throw new Error(reply.error)
  return new Session(frames, key, Buffer.concat([phoneNonce, un64(reply.nonce, 16)]), false)
}

const code = (phoneKey, pcKey, phoneNonce, pcNonce) =>
  String(sha256(Buffer.from('omnix-pc code'), phoneKey, pcKey, phoneNonce, pcNonce).readUInt32BE(0) % 1_000_000).padStart(6, '0')

/**
 * Подключение нового телефона, сторона ПК. [approve] показывает код и ждёт решения человека;
 * ключ сохраняется, только когда «совпадает» нажали и на ПК, и на телефоне.
 */
export async function acceptPairing(frames, request, pc, approve) {
  const ecdh = crypto.createECDH('prime256v1')
  const pcKey = ecdh.generateKeys()
  const pcNonce = crypto.randomBytes(16)
  frames.writeJson({ v: VERSION, commit: b64(sha256(pcKey, pcNonce)) })
  const phone = await frames.readJson()
  const phoneKey = un64(phone.key, 65)
  const phoneNonce = un64(phone.nonce, 16)
  frames.writeJson({ key: b64(pcKey), nonce: b64(pcNonce) })
  const key = hkdf(ecdh.computeSecret(phoneKey), Buffer.concat([phoneNonce, pcNonce]), 'omnix-pc pair')
  const phoneSaid = frames.readJson()
  phoneSaid.catch(() => {})
  const name = String(request.name ?? '').replace(/[^\p{L}\p{N} ._-]/gu, '').replace(/^[ ._-]+$/, '').slice(0, 40) || 'Телефон'
  const agreed = await approve({ name, code: code(phoneKey, pcKey, phoneNonce, pcNonce), gone: phoneSaid.then((m) => !m.ok, () => true) })
  // Отказ — просто закрытое соединение: телефон уже ждёт зашифрованный ответ.
  if (!agreed || !(await phoneSaid).ok) return null
  const id = crypto.randomBytes(8).toString('hex')
  // Уже зашифровано новым ключом: телефон убеждается, что ключи совпали.
  const session = new Session(frames, key, Buffer.concat([phoneNonce, pcNonce]), true)
  session.write({ phone: id, pc: pc.id, name: pc.name })
  return { id, name, key: b64(key) }
}

/** Подключение, сторона телефона. */
export async function requestPairing(frames, name, confirm) {
  frames.writeJson({ v: VERSION, t: 'pair', name })
  const first = await frames.readJson()
  if (first.error) throw new Error(first.error)
  const ecdh = crypto.createECDH('prime256v1')
  const phoneKey = ecdh.generateKeys()
  const phoneNonce = crypto.randomBytes(16)
  frames.writeJson({ key: b64(phoneKey), nonce: b64(phoneNonce) })
  const pc = await frames.readJson()
  const pcKey = un64(pc.key, 65)
  const pcNonce = un64(pc.nonce, 16)
  if (!sha256(pcKey, pcNonce).equals(un64(first.commit, 32))) throw new Error('COMMIT')
  const key = hkdf(ecdh.computeSecret(pcKey), Buffer.concat([phoneNonce, pcNonce]), 'omnix-pc pair')
  const ok = await confirm(code(phoneKey, pcKey, phoneNonce, pcNonce))
  frames.writeJson({ ok })
  if (!ok) return null
  const session = new Session(frames, key, Buffer.concat([phoneNonce, pcNonce]), false)
  const done = await session.read()
  return { phoneId: done.phone, pcId: done.pc, pcName: done.name, key: b64(key) }
}
