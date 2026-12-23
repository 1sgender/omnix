package com.omnix.assistant.agent.pc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** ПК ответил отказом ещё до шифрования: «этого телефона не знаю», «подключение выключено». */
class PcRefusedException(val code: String) : IOException(code)

internal fun JsonObject.text(name: String): String? = (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

/**
 * Кадры протокола `tools/pc/link.mjs`: 4 байта длины и содержимое. До шифрования кадры
 * маленькие, поэтому предел растёт только после сверки ключей.
 */
internal class PcFrames(input: InputStream, output: OutputStream) {
    private val input = DataInputStream(input.buffered())
    private val output = DataOutputStream(output.buffered())
    var limit: Int = MAX_OPEN_FRAME

    fun read(): ByteArray {
        val size = input.readInt()
        if (size !in 0..limit) throw IOException("bad frame size")
        return ByteArray(size).also(input::readFully)
    }

    fun write(payload: ByteArray) {
        output.writeInt(payload.size)
        output.write(payload)
        output.flush()
    }

    fun readJson(): JsonObject {
        val json = parse(read())
        json.text("error")?.let { throw PcRefusedException(it) }
        return json
    }

    fun writeJson(value: JsonObject) = write(value.toString().toByteArray())

    companion object {
        const val MAX_OPEN_FRAME = 4_096
        const val MAX_FRAME = 8 * 1024 * 1024

        fun parse(bytes: ByteArray): JsonObject = try {
            Json.parseToJsonElement(String(bytes)).jsonObject
        } catch (e: IllegalArgumentException) {
            throw IOException("bad json", e)
        }
    }
}

/** Зашифрованное соединение с ПК: свои ключи у каждого соединения и направления. */
internal class PcSession(private val frames: PcFrames, key: ByteArray, salt: ByteArray) {
    private val outgoing = Direction(PcCrypto.hkdf(key, salt, "omnix-pc c2s"))
    private val incoming = Direction(PcCrypto.hkdf(key, salt, "omnix-pc s2c"))

    init {
        frames.limit = PcFrames.MAX_FRAME
    }

    fun write(value: JsonObject) = frames.write(outgoing.run(Cipher.ENCRYPT_MODE, value.toString().toByteArray()))

    fun read(): JsonObject = PcFrames.parse(incoming.run(Cipher.DECRYPT_MODE, frames.read()))

    private class Direction(key: ByteArray) {
        private val key = SecretKeySpec(key, "AES")
        private var counter = 0L

        fun run(mode: Int, data: ByteArray): ByteArray {
            // Номер кадра — одноразовое число: повторить или переставить кадры нельзя.
            val nonce = ByteBuffer.allocate(NONCE).putInt(0).putLong(counter++).array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, key, GCMParameterSpec(TAG_BITS, nonce))
            return cipher.doFinal(data)
        }
    }

    companion object {
        private const val NONCE = 12
        private const val TAG_BITS = 128

        /** Приветствие уже подключённого телефона. */
        fun open(frames: PcFrames, phoneId: String, key: ByteArray): PcSession {
            val phoneNonce = PcCrypto.random()
            frames.writeJson(
                buildJsonObject {
                    put("v", PROTOCOL_VERSION)
                    put("t", "hello")
                    put("phone", phoneId)
                    put("nonce", PcCrypto.encode(phoneNonce))
                }
            )
            return PcSession(frames, key, phoneNonce + PcCrypto.bytes(frames.readJson(), "nonce", PcCrypto.NONCE_BYTES))
        }
    }
}

internal const val PROTOCOL_VERSION = 1

/** Что получилось при подключении: ключ и имена обеих сторон. */
internal data class PcPaired(val phoneId: String, val pcId: String, val pcName: String, val key: String)

/**
 * Подключение нового ПК, сторона телефона. ПК сначала присылает отпечаток своего ключа и только
 * потом сам ключ, поэтому подменить ключ посередине и подогнать под него шестизначный код нельзя.
 */
internal object PcPairing {

    /** [confirm] показывает код и ждёт ответа «такой же на компьютере». null — человек отказался. */
    suspend fun request(frames: PcFrames, phoneName: String, confirm: suspend (String) -> Boolean): PcPaired? {
        frames.writeJson(
            buildJsonObject {
                put("v", PROTOCOL_VERSION)
                put("t", "pair")
                put("name", phoneName)
            }
        )
        val commit = PcCrypto.bytes(frames.readJson(), "commit", PcCrypto.KEY_BYTES)
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val own = pair.public as ECPublicKey
        val phoneKey = PcCrypto.point(own)
        val phoneNonce = PcCrypto.random()
        frames.writeJson(
            buildJsonObject {
                put("key", PcCrypto.encode(phoneKey))
                put("nonce", PcCrypto.encode(phoneNonce))
            }
        )
        val pc = frames.readJson()
        val pcKey = PcCrypto.bytes(pc, "key", PcCrypto.POINT_BYTES)
        val pcNonce = PcCrypto.bytes(pc, "nonce", PcCrypto.NONCE_BYTES)
        if (!MessageDigest.isEqual(PcCrypto.sha256(pcKey, pcNonce), commit)) throw PcRefusedException("COMMIT")

        val secret = KeyAgreement.getInstance("ECDH").run {
            init(pair.private)
            doPhase(PcCrypto.publicKey(pcKey, own), true)
            generateSecret()
        }
        val salt = phoneNonce + pcNonce
        val key = PcCrypto.hkdf(secret, salt, "omnix-pc pair")
        val agreed = confirm(code(phoneKey, pcKey, phoneNonce, pcNonce))
        frames.writeJson(buildJsonObject { put("ok", agreed) })
        if (!agreed) return null
        val done = PcSession(frames, key, salt).read()
        return PcPaired(
            phoneId = done.text("phone") ?: throw IOException("no phone id"),
            pcId = done.text("pc") ?: throw IOException("no pc id"),
            pcName = done.text("name").orEmpty(),
            key = PcCrypto.encode(key)
        )
    }

    private fun code(phoneKey: ByteArray, pcKey: ByteArray, phoneNonce: ByteArray, pcNonce: ByteArray): String {
        val hash = PcCrypto.sha256("omnix-pc code".toByteArray(), phoneKey, pcKey, phoneNonce, pcNonce)
        val number = ByteBuffer.wrap(hash).int.toLong() and 0xFFFF_FFFFL
        return String.format(Locale.ROOT, "%06d", number % 1_000_000)
    }
}

internal object PcCrypto {
    const val NONCE_BYTES = 16
    const val KEY_BYTES = 32
    const val POINT_BYTES = 65
    private const val COORDINATE = 32
    private const val HMAC = "HmacSHA256"

    fun random(): ByteArray = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)

    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decode(text: String): ByteArray = try {
        Base64.getDecoder().decode(text)
    } catch (e: IllegalArgumentException) {
        throw IOException("bad base64", e)
    }

    fun bytes(json: JsonObject, field: String, length: Int): ByteArray =
        decode(json.text(field).orEmpty()).also { if (it.size != length) throw IOException("bad $field") }

    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            parts.forEach(::update)
            digest()
        }

    /** HKDF-SHA256 с выходом в 32 байта: одного блока хватает. */
    fun hkdf(key: ByteArray, salt: ByteArray, info: String): ByteArray = hmac(hmac(salt, key), info.toByteArray() + 1)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance(HMAC).run {
            init(SecretKeySpec(key, HMAC))
            doFinal(data)
        }

    /** Открытый ключ точкой без сжатия: 04, X, Y. */
    fun point(key: ECPublicKey): ByteArray = byteArrayOf(4) + coordinate(key.w.affineX) + coordinate(key.w.affineY)

    fun publicKey(point: ByteArray, sameCurve: ECPublicKey): java.security.PublicKey {
        if (point[0] != 4.toByte()) throw IOException("bad key")
        val x = BigInteger(1, point.copyOfRange(1, 1 + COORDINATE))
        val y = BigInteger(1, point.copyOfRange(1 + COORDINATE, POINT_BYTES))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), sameCurve.params))
    }

    private fun coordinate(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val trimmed = if (raw.size > COORDINATE) raw.copyOfRange(raw.size - COORDINATE, raw.size) else raw
        return ByteArray(COORDINATE - trimmed.size) + trimmed
    }
}

/** Ответ на команду: `ok` и поля результата или код отказа. */
internal fun JsonObject.isOk(): Boolean = this["ok"]?.jsonPrimitive?.booleanOrNull == true
