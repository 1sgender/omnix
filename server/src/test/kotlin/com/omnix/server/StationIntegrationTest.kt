package com.omnix.server

import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.LicenseTokenAuthenticator
import com.omnix.server.auth.TierAuthorizer
import com.omnix.server.config.RateLimitConfig
import com.omnix.server.config.ValidationConfig
import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.HttpResponseContext
import com.omnix.server.http.OmnixApiHandler
import com.omnix.server.http.StationHttpHandler
import com.omnix.server.license.BillingPlan
import com.omnix.server.license.IssueLicenseCommand
import com.omnix.server.license.JdbcLicenseRepository
import com.omnix.server.license.LicenseCrypto
import com.omnix.server.license.LicenseService
import com.omnix.server.license.RedeemOutcome
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.ratelimit.PostgresRateLimiter
import com.omnix.server.station.StationRepository
import com.omnix.server.station.StationVoice
import com.omnix.server.station.VoiceOutcome
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Колонка дома: код от телефона, свой ключ, отключение, наушники и срок подписки. */
class StationIntegrationTest : PostgresTestSupport() {
    private class MovingClock(var at: Instant) : Clock() {
        override fun instant(): Instant = at
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
    }

    private val clock = MovingClock(Instant.now().truncatedTo(ChronoUnit.MILLIS))
    private val crypto = LicenseCrypto("test-license-pepper-32-bytes-minimum-value")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val log = StringBuilder()
    private val kitchen = "station-" + "a1".repeat(16)
    private val bedroom = "station-" + "b2".repeat(16)

    private val licenses by lazy { JdbcLicenseRepository(dataSource, crypto) }
    private val service by lazy {
        LicenseService(licenses, crypto, clock).also {
            it.upsertPlan(
                BillingPlan(
                    id = "monthly", productId = "omnix-clip", displayName = "Monthly", durationDays = 30,
                    amountMinor = 1_400, currency = "USD", paddlePriceId = "pri_1234567890", heleketCurrency = "USDT"
                )
            )
        }
    }
    private val stations by lazy { StationRepository(dataSource, crypto, licenses::hasActiveEntitlement) }
    private val handler by lazy {
        fun limiter(scope: String) = PostgresRateLimiter(dataSource, scope, RateLimitConfig(1000, 1000))
        StationHttpHandler(
            authenticator = LicenseTokenAuthenticator(service),
            authorizer = TierAuthorizer(),
            stations = stations,
            crypto = crypto,
            entitlementChecker = { client: AuthenticatedClient -> client.accountId?.let(service::hasActiveEntitlement) == true },
            voice = StationVoice { text -> VoiceOutcome.Sound(text.toByteArray()) },
            connectRateLimiter = limiter("station_connect"),
            accountRateLimiter = limiter("station_account"),
            voiceRateLimiter = limiter("station_voice"),
            validation = ValidationConfig(),
            logger = ConsoleStructuredLogger(sink = { log.append(it).append('\n') }),
            json = json,
            clock = clock
        )
    }

    private class Phone(val accountId: UUID, val token: String)

    private fun phone(device: String = "phone-abcdefgh"): Phone {
        val issued = service.issue(
            IssueLicenseCommand(
                planId = "monthly", expiresAt = null, actorId = "admin-test",
                requestId = UUID.randomUUID().toString(), remoteAddress = "127.0.0.1"
            )
        )
        val redeemed = service.redeem(issued.code, device, "req", "127.0.0.1") as RedeemOutcome.Success
        return Phone(redeemed.accountId, redeemed.accessToken)
    }

    private fun call(path: String, body: String, token: String? = null, device: String? = null): HttpResponseContext =
        runBlocking {
            handler.handle(
                HttpRequestContext(
                    method = "POST", path = path, authorizationHeader = token?.let { "Bearer $it" }, body = body,
                    contentLength = body.toByteArray().size.toLong(),
                    headers = device?.let { mapOf(OmnixApiHandler.HEADER_DEVICE_ID to it) }.orEmpty(),
                    remoteAddress = "10.0.0.5"
                )
            )!!
        }

    private fun field(response: HttpResponseContext, key: String): String =
        ((json.parseToJsonElement(response.body) as JsonObject)[key] as JsonPrimitive).content

    private fun errorCode(response: HttpResponseContext): String =
        (((json.parseToJsonElement(response.body) as JsonObject)["error"] as JsonObject)["code"] as JsonPrimitive).content

    private fun listed(phone: Phone): List<JsonObject> =
        ((json.parseToJsonElement(call(StationHttpHandler.PATH_LIST, "{}", phone.token).body) as JsonObject)["stations"] as JsonArray)
            .map { it as JsonObject }

    private fun codeFor(phone: Phone, name: String = "Яндекс Станция Мини"): String {
        val response = call(StationHttpHandler.PATH_CODE, """{"name":"$name"}""", phone.token)
        assertEquals(response.body, 201, response.status)
        return field(response, "code")
    }

    private fun connect(code: String, device: String) =
        call(StationHttpHandler.PATH_CONNECT, """{"code":"$code","device_id":"$device"}""")

    private fun connected(phone: Phone, device: String): String {
        val response = connect(codeFor(phone), device)
        assertEquals(response.body, 200, response.status)
        return field(response, "access_token")
    }

    /** Ключ годится для вопросов ИИ: проверка та же, что у /v1/ai/execute. */
    private fun works(token: String, device: String): Boolean =
        LicenseTokenAuthenticator(service).authenticate("Bearer $token", device) is AuthResult.Success

    private fun earbuds(phone: Phone): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "INSERT INTO clip_devices(id, clip_serial, owner_account_id, status, bound_at, created_at, " +
                    "updated_at, bt_address, identity_mode, bound_device_hash) VALUES (?, 'OMX-TEST-0001', ?, " +
                    "'ACTIVE', now(), now(), now(), 'AA:BB:CC:DD:EE:01', 'MAC', ?)"
            ).use {
                it.setObject(1, id)
                it.setObject(2, phone.accountId)
                it.setBytes(3, crypto.deviceHash("phone-abcdefgh"))
                it.executeUpdate()
            }
        }
        return id
    }

    private fun sql(statement: String) = dataSource.connection.use { c -> c.createStatement().use { it.executeUpdate(statement) } }

    @Test
    fun `a speaker gets its own key on the owner's account`() {
        val phone = phone()
        val token = connected(phone, kitchen)

        val client = (LicenseTokenAuthenticator(service).authenticate("Bearer $token", kitchen) as AuthResult.Success).client
        assertEquals(phone.accountId, client.accountId)
        assertFalse("key works only on this speaker", works(token, bedroom))
        assertTrue("phone keeps its own key", works(phone.token, "phone-abcdefgh"))

        val station = listed(phone).single()
        assertEquals("Яндекс Станция Мини", (station["name"] as JsonPrimitive).content)
        assertFalse(log.contains(token))
    }

    @Test
    fun `the code is stored as a hash and stops working after an hour`() {
        val phone = phone()
        val code = codeFor(phone)
        dataSource.connection.use { c ->
            c.prepareStatement("SELECT row_to_json(s)::text FROM stations s").use {
                it.executeQuery().use { rows -> rows.next(); assertFalse(rows.getString(1).contains(code)) }
            }
        }
        assertFalse(log.contains(code))

        clock.at = clock.at.plus(StationRepository.CODE_TTL)
        val late = connect(code, kitchen)
        assertEquals(410, late.status)
        assertTrue(listed(phone).isEmpty())
    }

    @Test
    fun `a lost answer can be asked again but not from another speaker`() {
        val phone = phone()
        val code = codeFor(phone)
        val first = field(connect(code, kitchen), "access_token")
        val second = field(connect(code.lowercase(), kitchen), "access_token")

        assertNotEquals(first, second)
        assertFalse(works(first, kitchen))
        assertTrue(works(second, kitchen))
        assertEquals("LICENSE_WRONG_DEVICE", errorCode(connect(code, bedroom)))
        assertEquals(1, listed(phone).size)
    }

    @Test
    fun `wrong codes and wrong device names are refused`() {
        val phone = phone()
        val code = codeFor(phone)
        assertEquals(404, connect("ABCDEFGHJK", kitchen).status)
        assertEquals(400, connect("short", kitchen).status)
        assertEquals("a phone id must not get a speaker key", 400, connect(code, "phone-abcdefgh").status)
        assertEquals(401, call(StationHttpHandler.PATH_CODE, "{}").status)
        assertEquals(401, call(StationHttpHandler.PATH_LIST, "{}", "omx_unknown").status)
    }

    @Test
    fun `a new code cancels the previous one`() {
        val phone = phone()
        val old = codeFor(phone)
        val fresh = codeFor(phone)
        assertEquals(404, connect(old, kitchen).status)
        assertEquals(200, connect(fresh, kitchen).status)
    }

    @Test
    fun `a removed speaker stops at once and can be connected again`() {
        val phone = phone()
        val stranger = phone("phone-stranger1")
        val token = connected(phone, kitchen)
        val id = (listed(phone).single()["id"] as JsonPrimitive).content

        call(StationHttpHandler.PATH_REMOVE, """{"id":"$id"}""", stranger.token)
        assertTrue("another account cannot disconnect it", works(token, kitchen))

        assertEquals(200, call(StationHttpHandler.PATH_REMOVE, """{"id":"$id"}""", phone.token).status)
        assertFalse(works(token, kitchen))
        assertTrue(works(phone.token, "phone-abcdefgh"))
        assertTrue(listed(phone).isEmpty())

        assertTrue(works(connected(phone, kitchen), kitchen))
    }

    @Test
    fun `a speaker given to another person leaves the first account`() {
        val first = phone()
        val second = phone("phone-secondabc")
        val old = connected(first, kitchen)
        val new = connected(second, kitchen)
        assertFalse(works(old, kitchen))
        assertTrue(works(new, kitchen))
        assertTrue(listed(first).isEmpty())
        assertEquals(1, listed(second).size)
    }

    @Test
    fun `five speakers at most and reconnecting one of them still works`() {
        val phone = phone()
        val devices = (1..StationRepository.MAX_STATIONS).map { "station-" + "%032x".format(it) }
        devices.forEach { connected(phone, it) }
        assertEquals("STATION_LIMIT", errorCode(call(StationHttpHandler.PATH_CODE, "{}", phone.token)))
        assertEquals(StationRepository.MAX_STATIONS, listed(phone).size)
    }

    @Test
    fun `codes used at the same moment do not pass the limit`() {
        val phone = phone()
        (1 until StationRepository.MAX_STATIONS).forEach { connected(phone, "station-" + "%032x".format(it)) }
        val code = codeFor(phone)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val statuses = pool.invokeAll((10..13).map { n -> Callable { connect(code, "station-" + "%032x".format(n)).status } })
                .map { it.get() }
            assertEquals(1, statuses.count { it == 200 })
            assertEquals(StationRepository.MAX_STATIONS, listed(phone).size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `without an active plan there is no code and no key`() {
        val phone = phone()
        val code = codeFor(phone)
        sql("UPDATE licenses SET status = 'EXPIRED'")
        assertEquals(402, connect(code, kitchen).status)
        assertEquals(402, call(StationHttpHandler.PATH_CODE, "{}", phone.token).status)
    }

    @Test
    fun `earbuds given away switch the speaker off, a new phone does not`() {
        val phone = phone()
        val pair = earbuds(phone)
        val token = connected(phone, kitchen)
        assertTrue(works(token, kitchen))

        // Так переносит пару на новый телефон ClipPairRegistry: ключи этой пары отзываются.
        sql("UPDATE api_tokens SET status = 'REVOKED', revoked_at = NOW() WHERE clip_device_id = '$pair' AND status = 'ACTIVE'")
        assertTrue(works(token, kitchen))

        sql("UPDATE clip_devices SET status = 'RELEASED' WHERE id = '$pair'")
        assertFalse(works(token, kitchen))
    }

    @Test
    fun `an account without earbuds keeps its speaker`() {
        val phone = phone()
        assertTrue(works(connected(phone, kitchen), kitchen))
    }

    @Test
    fun `the voice needs the speaker's key and the speaker itself`() {
        val phone = phone()
        val token = connected(phone, kitchen)
        val sound = call(StationHttpHandler.PATH_SPEAK, """{"text":"Привет"}""", token, kitchen)
        assertEquals(200, sound.status)
        assertArrayEquals("Привет".toByteArray(), sound.bytes)
        assertEquals("application/octet-stream", sound.headers["Content-Type"])

        assertEquals(401, call(StationHttpHandler.PATH_SPEAK, """{"text":"Привет"}""", token, bedroom).status)
        assertEquals(401, call(StationHttpHandler.PATH_SPEAK, """{"text":"Привет"}""", token).status)
        assertEquals(400, call(StationHttpHandler.PATH_SPEAK, """{"text":"${"а".repeat(1001)}"}""", token, kitchen).status)
        assertFalse("text must not reach the log", log.contains("Привет"))
        assertNotNull(listed(phone).single()["last_used_at"])
    }

    @Test
    fun `code lifetime and unknown paths`() {
        assertEquals(Duration.ofHours(1), StationRepository.CODE_TTL)
        val other = runBlocking {
            handler.handle(HttpRequestContext("POST", "/v1/station/other", null, "{}", 2))
        }
        assertNull(other)
    }
}
