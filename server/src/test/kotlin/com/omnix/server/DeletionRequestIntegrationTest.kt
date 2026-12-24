package com.omnix.server

import com.omnix.server.admin.AdminAccountRepository
import com.omnix.server.admin.AdminAuditLog
import com.omnix.server.admin.AdminAuditQuery
import com.omnix.server.admin.AdminAuthService
import com.omnix.server.admin.AdminHttpHandler
import com.omnix.server.admin.AdminPasswords
import com.omnix.server.admin.AdminQueries
import com.omnix.server.admin.AdminRole
import com.omnix.server.admin.AdminSecurityPolicy
import com.omnix.server.admin.AdminSessionRepository
import com.omnix.server.admin.AdminSettingsService
import com.omnix.server.admin.DeletionAdminApi
import com.omnix.server.admin.FeatureFlagService
import com.omnix.server.admin.ProviderRuntimeOverrides
import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.Authenticator
import com.omnix.server.auth.ClientTier
import com.omnix.server.config.RateLimitConfig
import com.omnix.server.config.ValidationConfig
import com.omnix.server.http.DeletionRequestHttpHandler
import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.HttpResponseContext
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.privacy.DeletionRequestRepository
import com.omnix.server.ratelimit.PostgresRateLimiter
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Удаление памяти и истории вручную: просит человек, разрешает админ, стирает телефон. */
class DeletionRequestIntegrationTest : PostgresTestSupport() {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private lateinit var audit: AdminAuditLog
    private lateinit var accounts: AdminAccountRepository
    private lateinit var requests: DeletionRequestRepository
    private lateinit var admin: AdminHttpHandler

    @Before
    fun setUp() {
        audit = AdminAuditLog(dataSource)
        accounts = AdminAccountRepository(dataSource)
        requests = DeletionRequestRepository(dataSource)
        val sessions = AdminSessionRepository(dataSource)
        val policy = AdminSecurityPolicy()
        admin = AdminHttpHandler(
            auth = AdminAuthService(
                accounts = accounts,
                sessions = sessions,
                loginRateLimiter = PostgresRateLimiter(
                    dataSource, "admin_login", RateLimitConfig(policy.loginMaxAttempts, policy.loginMaxAttempts)
                ),
                policy = policy
            ),
            staticAuthenticator = null,
            accounts = accounts,
            sessions = sessions,
            audit = audit,
            settings = AdminSettingsService(dataSource, json),
            flags = FeatureFlagService(dataSource),
            queries = AdminQueries(dataSource),
            providerManager = mockk(relaxed = true),
            overrides = ProviderRuntimeOverrides(),
            deletions = DeletionAdminApi(requests, audit),
            json = json
        )
    }

    private fun seedAccount(): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now())
        dataSource.connection.use { c ->
            c.prepareStatement(
                "INSERT INTO accounts (id, external_ref, status, created_at, updated_at) VALUES (?, ?, 'ACTIVE', ?, ?)"
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "acc-$id")
                ps.setTimestamp(3, now)
                ps.setTimestamp(4, now)
                ps.executeUpdate()
            }
        }
        return id
    }

    private fun phone(accountId: UUID?, path: String, body: String, auth: String? = "Bearer omx_x"): HttpResponseContext =
        DeletionRequestHttpHandler(
            authenticator = object : Authenticator {
                override fun authenticate(authorizationHeader: String?): AuthResult =
                    if (authorizationHeader == null) AuthResult.MissingCredentials
                    else AuthResult.Success(AuthenticatedClient("app", ClientTier.PRO, accountId))
            },
            requests = requests,
            rateLimiter = PostgresRateLimiter(dataSource, "deletion", RateLimitConfig(1000, 1000)),
            validation = ValidationConfig(),
            logger = ConsoleStructuredLogger(sink = {}),
            json = json
        ).handle(
            HttpRequestContext(
                method = "POST", path = path, authorizationHeader = auth,
                body = body, contentLength = body.length.toLong(), remoteAddress = "10.0.0.5"
            )
        )!!

    private fun panel(token: String?, method: String, path: String, body: String = ""): HttpResponseContext = runBlocking {
        admin.handle(
            HttpRequestContext(
                method = method, path = path, authorizationHeader = token?.let { "Bearer $it" },
                body = body, contentLength = body.length.toLong(), remoteAddress = "10.0.0.9"
            )
        )!!
    }

    private fun sessionFor(role: AdminRole, name: String): String {
        accounts.create(name, AdminPasswords.hash("bootstrap-pass-123"), role, Instant.now())
        val login = panel(null, "POST", "/v1/admin/auth/login", """{"username":"$name","password":"bootstrap-pass-123"}""")
        return text(json.parseToJsonElement(login.body) as JsonObject, "token")
    }

    private fun text(obj: JsonObject, key: String) = (obj[key] as JsonPrimitive).content

    private fun rows(response: HttpResponseContext): List<JsonObject> =
        ((json.parseToJsonElement(response.body) as JsonObject)["requests"] as JsonArray).map { it as JsonObject }

    private fun ask(accountId: UUID, kind: String = "MEMORY"): String {
        val response = phone(accountId, CREATE, """{"kind":"$kind"}""")
        assertEquals(201, response.status)
        return text(rows(response).single(), "id")
    }

    private fun statusOf(accountId: UUID, id: String): String? =
        rows(phone(accountId, SYNC, """{"ids":["$id"]}""")).singleOrNull()?.let { text(it, "status") }

    @Test
    fun `nothing is allowed until an admin approves`() {
        val account = seedAccount()
        val id = ask(account)
        assertEquals("PENDING", statusOf(account, id))
        // Телефон не может сам объявить запрос выполненным без разрешения.
        phone(account, SYNC, """{"done":["$id"]}""")
        assertEquals("PENDING", statusOf(account, id))

        val token = sessionFor(AdminRole.ADMIN, "boss")
        val pending = rows(panel(token, "GET", "/v1/admin/deletions?status=PENDING"))
        assertEquals(id, text(pending.single(), "id"))
        assertEquals("MEMORY", text(pending.single(), "kind"))
        assertEquals(200, panel(token, "POST", "/v1/admin/deletions/$id/approve").status)
        assertEquals("APPROVED", statusOf(account, id))

        phone(account, SYNC, """{"done":["$id"]}""")
        assertEquals("DONE", statusOf(account, id))
        assertEquals(id, audit.find(AdminAuditQuery(action = "deletion.approve")).single().entityId)
    }

    @Test
    fun `a rejected request stays rejected and cannot be decided twice`() {
        val account = seedAccount()
        val id = ask(account, "CHAT_HISTORY")
        val token = sessionFor(AdminRole.SUPER_ADMIN, "root")
        assertEquals(200, panel(token, "POST", "/v1/admin/deletions/$id/reject").status)
        assertEquals("REJECTED", statusOf(account, id))
        assertEquals(409, panel(token, "POST", "/v1/admin/deletions/$id/approve").status)
        assertEquals("REJECTED", statusOf(account, id))
    }

    @Test
    fun `the person can take the request back before the admin decides`() {
        val account = seedAccount()
        val id = ask(account)
        phone(account, SYNC, """{"canceled":["$id"]}""")
        assertEquals("CANCELED", statusOf(account, id))
        val token = sessionFor(AdminRole.ADMIN, "boss")
        assertEquals(409, panel(token, "POST", "/v1/admin/deletions/$id/approve").status)
    }

    @Test
    fun `another account neither sees nor changes the request`() {
        val owner = seedAccount()
        val stranger = seedAccount()
        val id = ask(owner)
        assertEquals(null, statusOf(stranger, id))
        phone(stranger, SYNC, """{"canceled":["$id"]}""")
        assertEquals("PENDING", statusOf(owner, id))
    }

    @Test
    fun `support and viewer can look but not decide`() {
        val id = ask(seedAccount())
        listOf(AdminRole.SUPPORT to "helper", AdminRole.VIEWER to "watcher").forEach { (role, name) ->
            val token = sessionFor(role, name)
            assertEquals(200, panel(token, "GET", "/v1/admin/deletions").status)
            assertEquals(403, panel(token, "POST", "/v1/admin/deletions/$id/approve").status)
        }
    }

    @Test
    fun `bad input is refused`() {
        val account = seedAccount()
        assertEquals(400, phone(account, CREATE, """{"kind":"EVERYTHING"}""").status)
        assertEquals(400, phone(account, SYNC, "[]").status)
        assertEquals(401, phone(account, CREATE, """{"kind":"MEMORY"}""", auth = null).status)
        assertEquals(403, phone(null, CREATE, """{"kind":"MEMORY"}""").status)
        repeat(DeletionRequestRepository.MAX_OPEN) { ask(account) }
        assertEquals(429, phone(account, CREATE, """{"kind":"MEMORY"}""").status)
        val token = sessionFor(AdminRole.ADMIN, "boss")
        assertEquals(400, panel(token, "GET", "/v1/admin/deletions?status=BOGUS").status)
        assertEquals(404, panel(token, "POST", "/v1/admin/deletions/${UUID.randomUUID()}/approve").status)
    }

    private companion object {
        const val CREATE = DeletionRequestHttpHandler.PATH_CREATE
        const val SYNC = DeletionRequestHttpHandler.PATH_SYNC
    }
}
