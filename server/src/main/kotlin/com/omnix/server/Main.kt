package com.omnix.server

import com.omnix.server.auth.AlwaysGrantedEntitlementChecker
import com.omnix.server.auth.ClientTier
import com.omnix.server.auth.CompositeAuthenticator
import com.omnix.server.auth.EntitlementChecker
import com.omnix.server.auth.LicenseEntitlementChecker
import com.omnix.server.auth.LicenseTokenAuthenticator
import com.omnix.server.auth.TierAuthorizer
import com.omnix.server.auth.TokenAuthenticator
import com.omnix.server.billing.BillingService
import com.omnix.server.billing.HeleketBillingProvider
import com.omnix.server.billing.HeleketWebhookVerifier
import com.omnix.server.billing.JdbcBillingRepository
import com.omnix.server.billing.ReconciliationWorker
import com.omnix.server.billing.PaddleBillingProvider
import com.omnix.server.billing.PaddleWebhookVerifier
import com.omnix.server.config.ServerConfig
import com.zaxxer.hikari.HikariDataSource
import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.HttpResponseContext
import com.omnix.server.http.AppUpdateHttpHandler
import com.omnix.server.http.OmnixApiHandler
import com.omnix.server.http.LicenseBillingHttpHandler
import com.omnix.server.http.ProxyRequestSecurity
import com.omnix.server.http.RequestOriginResult
import kotlinx.coroutines.TimeoutCancellationException
import com.omnix.server.license.JdbcLicenseRepository
import com.omnix.server.license.LicenseCrypto
import com.omnix.server.license.LicenseService
import com.omnix.server.license.PlanQuotaGate
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.persistence.DatabaseFactory
import com.omnix.server.persistence.DatabaseMigrator
import com.omnix.server.persistence.PostgresSingleInstanceGuard
import com.omnix.server.observability.Metrics
import com.omnix.server.provider.DefaultProviderSelectionPolicy
import com.omnix.server.provider.GeminiProvider
import com.omnix.server.provider.GroqProvider
import com.omnix.server.provider.OkHttpTransport
import com.omnix.server.provider.OpenRouterProvider
import com.omnix.server.provider.ProviderHealthTracker
import com.omnix.server.provider.ProviderManager
import com.omnix.server.ratelimit.PostgresRateLimiter
import com.omnix.server.router.AiRouter
import com.omnix.server.usage.AsyncUsageTracker
import com.omnix.server.usage.JdbcUsageRepository
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Composition root OMNIX API.
 *
 * HTTP-слой — встроенный в JDK `com.sun.net.httpserver`. Это осознанный выбор:
 * сервису нужен один POST-эндпоинт, а добавление Ktor/Spring притащило бы
 * десятки транзитивных зависимостей ради того же результата. Вся логика
 * лежит в [OmnixApiHandler], поэтому переезд на Ktor — это замена ~40 строк
 * транспортного кода.
 */
object ServerBootstrap {

    /**
     * C-01 fix: контейнер для ресурсов с временем жизни == время жизни JVM.
     *
     * До этого [buildHandler] возвращал только [OmnixApiHandler], а
     * `dataSource` / `usageTracker` / `instanceGuard` оставались в локальных
     * переменных — shutdown hook из `main()` не мог до них дотянуться, и
     * модуль не компилировался.
     *
     * Порядок закрытия в [close] важен: сначала останавливаем usage worker
     * (он пишет в БД и ему нужен живой dataSource), затем снимаем advisory
     * lock, затем закрываем пул соединений. Все шаги обёрнуты в
     * `runCatching`, чтобы сбой на одном шаге не помешал закрыть остальные.
     */
    data class ServerResources(
        val handler: OmnixApiHandler,
        val dataSource: HikariDataSource,
        val usageTracker: AsyncUsageTracker,
        val reconciliationWorker: ReconciliationWorker?,
        val instanceGuard: PostgresSingleInstanceGuard?,
    ) : AutoCloseable {
        override fun close() {
            runCatching { usageTracker.shutdown() }
            runCatching { reconciliationWorker?.shutdown() }
            runCatching { instanceGuard?.close() }
            runCatching { dataSource.close() }
        }
    }

    /**
     * C-01 test helper: handle на запущенный сервер с тем же shutdown-порядком,
     * что и JVM shutdown hook. Используется интеграционным тестом на старт/
     * стоп и в будущем — всеми in-process smoke tests.
     *
     * Порядок остановки в [close] должен в точности совпадать с порядком в
     * shutdown hook main(): stop(0) → cancel scope'ы → shutdown executors →
     * close resources. Любое рассинхронизирование здесь и в main() — это
     * скрытый баг, поэтому логика написана один раз и переиспользуется.
     */
    class RunningServer(
        val server: HttpServer,
        private val requestScope: CoroutineScope,
        private val healthScope: CoroutineScope,
        private val healthExecutor: ExecutorService,
        private val kickoffExecutor: ExecutorService,
        private val resources: ServerResources,
    ) : AutoCloseable {
        val localPort: Int get() = server.address.port

        override fun close() {
            // 1) Прекращаем принимать новые соединения.
            runCatching { server.stop(0) }
            // 2) Отменяем in-flight корутины (cancellation стекет в OkHttpTransport).
            runCatching { requestScope.cancel() }
            runCatching { healthScope.cancel() }
            // 3) Закрываем тред-пулы.
            runCatching { healthExecutor.shutdown() }
            runCatching { kickoffExecutor.shutdown() }
            runCatching { healthExecutor.awaitTermination(3, TimeUnit.SECONDS) }
            runCatching { kickoffExecutor.awaitTermination(3, TimeUnit.SECONDS) }
            // 4) Закрываем DB / usage tracker / instance guard.
            runCatching { resources.close() }
        }
    }

    /**
     * Поднимает HttpServer на указанном порту (0 = random port, полезно в
     * тестах) и регистрирует все обработчики. Возвращает [RunningServer],
     * который [AutoCloseable] — в тестах используем `.use { ... }`.
     */
    fun bindServer(
        config: ServerConfig,
        resources: ServerResources,
        port: Int = config.port,
    ): RunningServer {
        val handler = resources.handler
        val proxySecurity = ProxyRequestSecurity(config.deployment)
        val logger = ConsoleStructuredLogger()

        val ioDispatcher = Dispatchers.IO
        val requestScope = CoroutineScope(SupervisorJob() + ioDispatcher)

        val healthExecutor = Executors.newCachedThreadPool { r ->
            Thread(r, "omnix-health").apply { isDaemon = true }
        }
        val healthScope = CoroutineScope(
            SupervisorJob() + healthExecutor.asCoroutineDispatcher()
        )
        // @Volatile неприменим к локальным переменным Kotlin; кэш health-ответа
        // защищается AtomicReference (чтение/запись из корутин healthScope).
        val cachedHealth = AtomicReference<Pair<Long, String>?>(null)

        val bulkheads = com.omnix.server.http.RequestBulkheads(config.concurrency)
        logger.info(
            "server backpressure configured",
            "maxInFlight" to config.concurrency.maxInFlight.toString(),
            "maxAiInFlight" to config.concurrency.maxAiInFlight.toString(),
            "maxSttInFlight" to config.concurrency.maxSttInFlight.toString(),
            "maxSearchInFlight" to config.concurrency.maxSearchInFlight.toString()
        )

        val server = HttpServer.create(
            InetSocketAddress(config.deployment.bindHost, port), 512
        )
        val kickoffExecutor = Executors.newCachedThreadPool { r ->
            Thread(r, "omnix-kickoff").apply { isDaemon = true }
        }
        server.executor = kickoffExecutor

        fun respond(exchange: HttpExchange, response: HttpResponseContext) {
            try {
                val bytes = response.body.toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                response.headers.forEach { (k, v) -> exchange.responseHeaders.set(k, v) }
                if (exchange.requestMethod == "HEAD") {
                    exchange.sendResponseHeaders(response.status, -1)
                } else {
                    exchange.sendResponseHeaders(response.status, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
            } catch (t: Throwable) {
                logger.warn("failed to write response", "error" to t.javaClass.simpleName)
            } finally {
                runCatching { exchange.close() }
            }
        }

        server.createContext("/v1/health") { exchange ->
            healthScope.launch {
                val now = System.currentTimeMillis()
                val body = cachedHealth.get()?.takeIf { now - it.first < HEALTH_RESPONSE_CACHE_MS }?.second
                    ?: run {
                        // handler.healthSnapshot() уже возвращает готовый JSON
                        // (собирается в buildResources из provider snapshot);
                        // мы только кэшируем его на 2 секунды, чтобы балансер
                        // не гонял formatter на каждый ping.
                        val fresh = handler.healthSnapshot()
                        cachedHealth.set(now to fresh)
                        fresh
                    }
                runCatching {
                    val bytes = body.toByteArray(StandardCharsets.UTF_8)
                    exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                    exchange.responseHeaders.set("Cache-Control", "no-cache")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }.exceptionOrNull()?.let {
                    logger.warn("health response failed", "error" to it.javaClass.simpleName)
                }
                runCatching { exchange.close() }
            }
        }

        server.createContext("/") { exchange: HttpExchange ->
            requestScope.launch {
                val permit = bulkheads.tryEnter(exchange.requestURI.path)
                if (permit == null) {
                    logger.warn("server overloaded: concurrency limit reached", "path" to exchange.requestURI.path)
                    respond(exchange, bulkheads.busyResponse())
                    return@launch
                }
                try {
                    handleExchange(exchange, handler, proxySecurity, config, logger)
                } finally {
                    permit.close()
                }
            }
        }

        server.start()
        return RunningServer(server, requestScope, healthScope, healthExecutor, kickoffExecutor, resources)
    }

    fun buildResources(config: ServerConfig): ServerResources {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = false
        }

        val logger = ConsoleStructuredLogger()
        val metrics = Metrics()
        val transport = OkHttpTransport()

        val configsById = config.providers.associateBy { it.id }

        val providers = config.providers.map { providerConfig ->
            when (providerConfig.id) {
                com.omnix.server.provider.ProviderId.GROQ ->
                    GroqProvider(providerConfig, transport, json, logger)
                com.omnix.server.provider.ProviderId.GEMINI ->
                    GeminiProvider(providerConfig, transport, json, logger)
                com.omnix.server.provider.ProviderId.OPENROUTER ->
                    OpenRouterProvider(providerConfig, transport, json, logger)
                com.omnix.server.provider.ProviderId.ANTHROPIC ->
                    com.omnix.server.provider.AnthropicProvider(providerConfig, transport, json, logger)
            }
        }

        val health = ProviderHealthTracker(config.circuitBreaker)
        // Control Plane §12: runtime-overrides (priority/enabled) поверх startup-конфига.
        val providerOverrides = com.omnix.server.admin.ProviderRuntimeOverrides()

        // Smart Provider Router: выбор лучшего провайдера по измеренным
        // latency/errors/429 и конфигурируемым ценам (USD/1М токенов из admin
        // settings), а не только по статическому приоритету. Cold start —
        // прежний статический порядок.
        val performanceTracker = com.omnix.server.provider.ProviderPerformanceTracker()
        val costPriceSource = com.omnix.server.provider.CostPriceSource()
        val selectionPolicy = com.omnix.server.provider.SmartProviderSelectionPolicy(
            configsById, health, providerOverrides, performanceTracker,
            prices = {
                com.omnix.server.provider.SmartProviderSelectionPolicy.costEstimates(costPriceSource.get())
            }
        )

        val providerManager = ProviderManager(
            providers = providers,
            configs = configsById,
            health = health,
            policy = config.executionPolicy,
            selectionPolicy = selectionPolicy,
            logger = logger,
            metrics = metrics,
            performance = performanceTracker
        )

        val licenseConfig = requireNotNull(config.licenseSubsystem) {
            "Persistent license subsystem is required; configure DATABASE_URL, LICENSE_CODE_PEPPER and BILLING_PLANS"
        }
        val dataSource = DatabaseFactory.create(licenseConfig.database)
        val instanceGuard = try {
            DatabaseMigrator(dataSource).migrate()
            if (config.deployment.isProduction) {
                PostgresSingleInstanceGuard.acquire(dataSource)
            } else {
                null
            }
        } catch (failure: Throwable) {
            dataSource.close()
            throw failure
        }

        val usageRepository = JdbcUsageRepository(dataSource)

        // AR-05: асинхронный пайплайн записи usage с bounded retry и лимитами.
        val usageTracker = AsyncUsageTracker(
            repository = usageRepository,
            limits = config.usageLimits,
            costs = config.tokenCosts,
            logger = logger,
            metrics = metrics
        ).also { it.start() }

        // Тест моделей админом (ADMIN_ACCOUNT_IDS): выбор провайдера и подпись
        // модели только для этих аккаунтов.
        val adminAccess = com.omnix.server.admin.AdminModelAccess(config.adminAccountIds, config.providers)

        // Бюджет ИИ на человека в деньгах, порциями: общий для ответов ИИ, поиска и распознавания речи.
        val aiPrices = com.omnix.server.license.AiPrices(config.pro, config.freeKeyProviders)
        val aiBudgetGate = com.omnix.server.license.AiBudgetGate(usageRepository, aiPrices)
        val proBudgetGuard = com.omnix.server.license.ProBudgetGuard(
            usageRepository,
            config.pro,
            claudeConfigured = config.providers.any {
                it.id == com.omnix.server.provider.ProviderId.ANTHROPIC && it.enabled && it.hasKey
            }
        )
        val router = AiRouter(
            providerManager = providerManager,
            usageRepository = usageRepository,
            usageTracker = usageTracker,
            validation = config.validation,
            privacyPolicy = config.privacy,
            generation = config.generation,
            logger = logger,
            metrics = metrics,
            // Дневные квоты тарифа поверх Postgres (authoritative подсчёт).
            planQuotaGate = PlanQuotaGate(usageRepository),
            adminAccess = adminAccess,
            proBudgetGuard = proBudgetGuard,
            aiBudgetGate = aiBudgetGate,
            freeKeyProviders = config.freeKeyProviders
        )

        val licenseCrypto = LicenseCrypto(licenseConfig.codePepper)
        val licenseRepository = JdbcLicenseRepository(dataSource, licenseCrypto)
        val licenseService = LicenseService(licenseRepository, licenseCrypto)
        licenseConfig.plans.forEach(licenseService::upsertPlan)

        val billingRepository = JdbcBillingRepository(dataSource)
        val billingProviders = listOf(
            PaddleBillingProvider(licenseConfig.paddle, transport, json),
            HeleketBillingProvider(licenseConfig.heleket, transport, json)
        )
        val billingService = BillingService(
            billingRepository = billingRepository,
            licenseRepository = licenseRepository,
            providers = billingProviders
        )

        // P1-3: фоновая видимость зависших reconciliation-заказов
        // (только чтение + метрики; разбор по docs/RUNBOOK.md §5).
        val reconciliationWorker = ReconciliationWorker(
            orderSource = billingRepository::findStaleReconciliationOrders,
            logger = logger,
            metrics = metrics
        ).also { it.start() }

        // ADMIN-права выдаются только явно перечисленным статическим клиентам.
        // S-02: строгая regex-валидация clientId. Невалидные значения отбрасываются
        // (fail-closed) и логируются без раскрытия полного значения — достаточно
        // длины/позиции для диагностики. clientId НЕ является секретом (это
        // мнемоника из конфига вроде "android-1"), но мы всё равно не логируем
        // его целиком, т.к. админ мог по ошибке положить туда токен.
        val adminClientIdRegex = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
        val adminClients = (System.getenv("OMNIX_ADMIN_CLIENTS") ?: "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { candidate ->
                if (adminClientIdRegex.matches(candidate)) {
                    candidate
                } else {
                    logger.warn(
                        "ignoring invalid OMNIX_ADMIN_CLIENTS entry",
                        "length" to candidate.length.toString(),
                        "reason" to "does not match clientId pattern [A-Za-z0-9][A-Za-z0-9_.-]{0,63}"
                    )
                    null
                }
            }
            .toSet()
        val staticAuthenticator = TokenAuthenticator(config.staticClientTokens) { clientId ->
            if (clientId in adminClients) ClientTier.ADMIN else ClientTier.FREE
        }
        val authenticator = CompositeAuthenticator(
            staticAuthenticator,
            LicenseTokenAuthenticator(licenseService)
        )
        val authorizer = TierAuthorizer()
        // OMNIX Clip: криптографическая привязка устройства (V008) — тот же
        // composite authenticator; challenge/attest привязывают клип к аккаунту.
        // Репозиторий общий: attest-путь + soft-привязка в validate-ответе.
        val clipDevices = com.omnix.server.clip.JdbcClipDeviceRepository(dataSource)
        // V012: реестр пар по BT-адресу (временная схема до прошивки с ключом)
        // и каталог моделей. Тот же LicenseCrypto: привязка пары выдаёт
        // лицензию и omx_-токен так же, как redeem кода.
        val clipPairRegistry = com.omnix.server.clip.ClipPairRegistry(
            dataSource = dataSource,
            crypto = licenseCrypto,
            config = config.clipPairs
        )
        val clipHttpHandler = com.omnix.server.clip.ClipHttpHandler(
            authenticator = authenticator,
            authorizer = authorizer,
            attestationService = com.omnix.server.clip.ClipAttestationService(
                clipDevices
            ),
            rateLimiter = PostgresRateLimiter(
                dataSource, "clip_attest", licenseConfig.authenticatedRateLimit
            ),
            validation = config.validation,
            logger = logger,
            json = json,
            pairRegistry = clipPairRegistry,
            isOperatorAccount = adminAccess::isAdmin,
            adminAudit = com.omnix.server.admin.AdminAuditLog(dataSource)
        )
        val licenseHttpHandler = LicenseBillingHttpHandler(
            authenticator = authenticator,
            authorizer = authorizer,
            licenseService = licenseService,
            billingService = billingService,
            paddleWebhookVerifier = PaddleWebhookVerifier(licenseConfig.paddle, json),
            heleketWebhookVerifier = HeleketWebhookVerifier(licenseConfig.heleket, json),
            redeemRateLimiter = PostgresRateLimiter(
                dataSource, "license_redeem", licenseConfig.redeemRateLimit
            ),
            authenticatedRateLimiter = PostgresRateLimiter(
                dataSource, "license_auth", licenseConfig.authenticatedRateLimit
            ),
            webhookRateLimiter = PostgresRateLimiter(
                dataSource, "billing_webhook", licenseConfig.webhookRateLimit
            ),
            validation = config.validation,
            logger = logger,
            json = json,
            clipDevices = clipDevices,
            adminAccess = adminAccess,
            clipPairConfig = config.clipPairs,
            usageRepository = usageRepository,
            aiPrices = aiPrices,
            proBudgetGuard = proBudgetGuard
        )

        // CR-15: health-лямбда и metrics-лямбда вынесены в явные функции для
        // того, чтобы отдельный health-kickoff в main() не дублировал логику
        // форматирования и мог использовать кэш.
        val healthProvider: () -> String = {
            val snapshot = providerManager.healthSnapshot()
            buildString {
                append("""{"status":"ok","providers":{""")
                append(
                    snapshot.entries.joinToString(",") { (id, s) ->
                        """"${id.name}":{"status":"${s.status}","circuit":"${s.circuitState}"}"""
                    }
                )
                append("}}")
            }
        }

        // ── OMNIX Control Plane (admin auth/RBAC/audit/settings/flags) ──────
        val adminAccountRepository = com.omnix.server.admin.AdminAccountRepository(dataSource)
        val adminSessionRepository = com.omnix.server.admin.AdminSessionRepository(dataSource)
        val adminAuditLog = com.omnix.server.admin.AdminAuditLog(dataSource)
        val adminSettings = com.omnix.server.admin.AdminSettingsService(
            dataSource,
            json,
            com.omnix.server.admin.PaymentSettings.fromEnv(System.getenv("PAYMENT_CONTACTS"))
        )
        // Smart Router: цены провайдеров теперь читаются из admin settings
        // (USD за 1М токенов, секция cost) — обновления подхватываются на
        // каждый отбор без рестарта.
        costPriceSource.set { adminSettings.cost() }
        val featureFlags = com.omnix.server.admin.FeatureFlagService(dataSource)
        val adminPolicy = com.omnix.server.admin.AdminSecurityPolicy()
        val adminAuthService = com.omnix.server.admin.AdminAuthService(
            accounts = adminAccountRepository,
            sessions = adminSessionRepository,
            // Brute-force: переиспользование персистентного лимитера; попытки
            // логина считаются и в минуту, и в сутки (reset после успеха).
            loginRateLimiter = PostgresRateLimiter(
                dataSource,
                "admin_login",
                com.omnix.server.config.RateLimitConfig(
                    perMinute = adminPolicy.loginMaxAttempts,
                    perDay = adminPolicy.loginMaxAttempts
                )
            ),
            policy = adminPolicy
        )
        val adminQueries = com.omnix.server.admin.AdminQueries(dataSource)
        // Ручная оплата тарифов (пока нет договора с банком): заявки поверх billing_orders.
        val manualOrders = com.omnix.server.billing.ManualOrderRepository(dataSource, billingRepository)
        val manualPaymentAdminApi = com.omnix.server.admin.ManualPaymentAdminApi(manualOrders, adminAuditLog)
        val manualPaymentHandler = com.omnix.server.http.ManualPaymentHttpHandler(
            authenticator = authenticator,
            authorizer = authorizer,
            orders = manualOrders,
            paymentSettings = adminSettings::payments,
            rateLimiter = PostgresRateLimiter(
                dataSource, "manual_payment", licenseConfig.authenticatedRateLimit
            ),
            validation = config.validation,
            logger = logger,
            json = json
        )
        // Удаление памяти и истории вручную: просит человек, разрешает админ, стирает телефон.
        val deletionRequests = com.omnix.server.privacy.DeletionRequestRepository(dataSource)
        val deletionRequestHandler = com.omnix.server.http.DeletionRequestHttpHandler(
            authenticator = authenticator,
            requests = deletionRequests,
            rateLimiter = PostgresRateLimiter(
                dataSource, "deletion_request", licenseConfig.authenticatedRateLimit
            ),
            validation = config.validation,
            logger = logger,
            json = json
        )
        // Колонка дома: телефон просит для неё код, колонка меняет его на свой ключ.
        val entitlementChecker = buildEntitlementChecker(
            config = config,
            licenseService = licenseService,
            logger = logger
        )
        val stationHandler = com.omnix.server.http.StationHttpHandler(
            authenticator = authenticator,
            authorizer = authorizer,
            stations = com.omnix.server.station.StationRepository(
                dataSource, licenseCrypto, licenseRepository::hasActiveEntitlement
            ),
            crypto = licenseCrypto,
            entitlementChecker = entitlementChecker::isEntitled,
            voice = buildStationVoice(logger),
            connectRateLimiter = PostgresRateLimiter(
                dataSource, "station_connect", licenseConfig.redeemRateLimit
            ),
            accountRateLimiter = PostgresRateLimiter(
                dataSource, "station_account", licenseConfig.authenticatedRateLimit
            ),
            voiceRateLimiter = PostgresRateLimiter(dataSource, "station_voice", config.stationVoiceRateLimit),
            validation = config.validation,
            logger = logger,
            json = json
        )
        val adminSpaHandler = com.omnix.server.admin.AdminSpaHandler()
        // Публичная политика конфиденциальности (GET /privacy): без авторизации.
        val privacyPageHandler = com.omnix.server.privacy.PrivacyPageHandler(System.getenv("PRIVACY_CONTACT_EMAIL"))
        val adminHttpHandler = com.omnix.server.admin.AdminHttpHandler(
            auth = adminAuthService,
            staticAuthenticator = staticAuthenticator,
            accounts = adminAccountRepository,
            sessions = adminSessionRepository,
            audit = adminAuditLog,
            settings = adminSettings,
            flags = featureFlags,
            queries = adminQueries,
            providerManager = providerManager,
            overrides = providerOverrides,
            manualPayments = manualPaymentAdminApi,
            deletions = com.omnix.server.admin.DeletionAdminApi(deletionRequests, adminAuditLog),
            json = json
        )
        // Экран «Наушники» (V012): свой префикс /v1/admin/earbuds, ставится
        // ПЕРЕД adminHttpHandler — тот отвечает 404 на неизвестные /v1/admin/….
        val clipAdminHandler = com.omnix.server.clip.ClipAdminHttpHandler(
            auth = adminAuthService,
            staticAuthenticator = staticAuthenticator,
            registry = clipPairRegistry,
            audit = adminAuditLog,
            json = json
        )
        // Control Plane SPA: issue/revoke лицензий из панели под админ-сессией
        // (раньше — только static-токен).
        licenseHttpHandler.adminAuthService = adminAuthService
        // Apply при старте: сохранённые routing-overrides вступают в силу
        // без пересборки (Validate→Persist→Audit выполнены в момент PUT).
        adminHttpHandler.applyOverrides(adminSettings.ai())
        bootstrapAdminAccount(adminAccountRepository, adminAuditLog, logger)

        val appUpdateHandler = AppUpdateHttpHandler()
        val handler = OmnixApiHandler(
            authenticator = authenticator,
            authorizer = authorizer,
            rateLimiter = PostgresRateLimiter(dataSource, "ai_execute", config.rateLimit, AI_DAY_SCOPES),
            translatorRateLimiter = PostgresRateLimiter(
                dataSource, "ai_translator", config.translatorRateLimit, AI_DAY_SCOPES
            ),
            router = router,
            validation = config.validation,
            logger = logger,
            metrics = metrics,
            json = json,
            healthProvider = healthProvider,
            speechToText = buildSpeechToText(config, transport, logger),
            searchProvider = buildSearchProvider(config, transport, logger),
            musicCatalog = buildMusicCatalog(config, transport, logger),
            musicRateLimiter = PostgresRateLimiter(dataSource, "music", config.musicRateLimit),
            aiBudgetGate = aiBudgetGate,
            usageRepository = usageRepository,
            metricsProvider = { renderMetrics(metrics) },
            prometheusMetricsProvider = { metrics.prometheus() },
            // AR-06: выбор реализации чекера — production-по-умолчанию через
            // LicenseService, а при dev-режиме — AlwaysGranted (без биллинга).
            // НЕ допускаем AlwaysGranted в production-окружении: fail-closed.
            entitlementChecker = entitlementChecker::isEntitled,
            // Control Plane: admin-маршруты /v1/admin/… первым слоем,
            // лицензионные (issue/revoke, redeem, checkout, webhooks) — следом.
            extensionHandler = { request ->
                privacyPageHandler.handle(request) ?:
                    adminSpaHandler.handle(request) ?:
                    clipAdminHandler.handle(request) ?:
                    adminHttpHandler.handle(request) ?:
                    manualPaymentHandler.handle(request) ?:
                    deletionRequestHandler.handle(request) ?:
                    stationHandler.handle(request) ?:
                    licenseHttpHandler.handle(request) ?:
                    appUpdateHandler.handle(request) ?:
                    clipHttpHandler.handle(request)
            },
            // Публикуем healthProvider для внешнего kickoff в main().
            healthProviderFunc = healthProvider
        )
        return ServerResources(
            handler = handler,
            dataSource = dataSource,
            usageTracker = usageTracker,
            reconciliationWorker = reconciliationWorker,
            instanceGuard = instanceGuard,
        )
    }

    private fun renderMetrics(metrics: Metrics): String {
        fun render(value: Any): String = when (value) {
            is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (k, v) ->
                """"$k":${render(v ?: 0)}"""
            }
            is Number -> value.toString()
            else -> """"$value""""
        }
        return render(metrics.snapshot())
    }

    /**
     * OMNIX Control Plane: one-time bootstrap SUPER_ADMIN.
     *
     * Создаёт первого оператора ТОЛЬКО если (а) таблица admin_accounts пуста
     * и (б) заданы оба env: OMNIX_ADMIN_BOOTSTRAP_USERNAME и
     * OMNIX_ADMIN_BOOTSTRAP_PASSWORD. Пароль < 12 символов — fail-fast
     * (сервер не стартует со слабым bootstrap-паролем). Событие пишется
     * в admin_audit_log. Повторные старты — no-op.
     */
    private fun bootstrapAdminAccount(
        accounts: com.omnix.server.admin.AdminAccountRepository,
        audit: com.omnix.server.admin.AdminAuditLog,
        logger: StructuredLogger
    ) {
        val username = System.getenv("OMNIX_ADMIN_BOOTSTRAP_USERNAME")?.trim().orEmpty()
        val password = System.getenv("OMNIX_ADMIN_BOOTSTRAP_PASSWORD") ?: ""
        if (accounts.count() > 0) return
        if (username.isEmpty() || password.isEmpty()) {
            logger.warn(
                "no admin accounts and no bootstrap credentials; Control Plane login disabled",
                "hint" to "set OMNIX_ADMIN_BOOTSTRAP_USERNAME/OMNIX_ADMIN_BOOTSTRAP_PASSWORD"
            )
            return
        }
        if (!Regex("^[a-zA-Z0-9][a-zA-Z0-9_.-]{2,63}$").matches(username)) {
            error("OMNIX_ADMIN_BOOTSTRAP_USERNAME must match [a-zA-Z0-9][a-zA-Z0-9_.-]{2,63}")
        }
        if (password.length < com.omnix.server.admin.AdminPasswords.MIN_PASSWORD_LENGTH) {
            error(
                "OMNIX_ADMIN_BOOTSTRAP_PASSWORD must be at least " +
                    com.omnix.server.admin.AdminPasswords.MIN_PASSWORD_LENGTH + " characters"
            )
        }
        val account = accounts.create(
            username = username,
            passwordHash = com.omnix.server.admin.AdminPasswords.hash(password),
            role = com.omnix.server.admin.AdminRole.SUPER_ADMIN,
            now = java.time.Instant.now()
        )
        audit.append(
            actor = "system:bootstrap", action = "admin.bootstrap", entityType = "ADMIN_ACCOUNT",
            entityId = account.id.toString(), oldValue = "{}",
            newValue = """{"username":"$username","role":"SUPER_ADMIN"}""",
            remoteAddress = null, sessionId = null, requestId = null
        )
        logger.info("control plane bootstrap admin created", "username" to username)
    }
}

/**
 * AR-06: выбор EntitlementChecker на основании DeploymentEnvironment.
 *
 * - В PRODUCTION — только [LicenseEntitlementChecker] (обязательно должен
 *   видеть активную лицензию/подписку). AlwaysGranted в этом окружении
 *   под запретом: fail-closed (приложение не стартует).
 * - В staging/development/testing можно включить AlwaysGranted только явно
 *   через `OMNIX_DEV_SKIP_ENTITLEMENT=true` — это требуется для запуска AI
 *   пути без поднятой billing/DB-инфраструктуры.
 */
private fun buildEntitlementChecker(
    config: ServerConfig,
    licenseService: LicenseService,
    logger: StructuredLogger
): EntitlementChecker {
    val devSkipEntitlement = System.getenv("OMNIX_DEV_SKIP_ENTITLEMENT")
        ?.lowercase()?.let { it == "true" || it == "1" || it == "yes" } == true

    return when {
        config.deployment.isProduction && devSkipEntitlement -> {
            throw IllegalStateException(
                "OMNIX_DEV_SKIP_ENTITLEMENT must NOT be enabled in production"
            )
        }
        !config.deployment.isProduction && devSkipEntitlement -> {
            logger.warn(
                "entitlement checks DISABLED (AlwaysGranted); do NOT use in production",
                "env" to config.deployment.environment.name
            )
            AlwaysGrantedEntitlementChecker()
        }
        else -> LicenseEntitlementChecker(licenseService)
    }
}


/**
 * CR-15/CR-06/CR-05: собственно HTTP-обвязка для запроса.
 *
 * - CR-15: без runBlocking; выполняется в requestScope корутине.
 * - CR-06: оборачивает body-read + handler в withTimeout(effectiveDeadlineMs);
 *   эффективный deadline = min(SERVER_REQUEST_DEADLINE_MS, X-Request-Deadline).
 *   При истечении — отвечает 504 PROVIDER_TIMEOUT.
 * - CR-05: coroutine cancellation стекает вниз до OkHttpTransport, где
 *   уже существует invokeOnCancellation { call.cancel() } для реального
 *   upstream cancel.
 *
 * ⚠ Ограничение JDK com.sun.net.httpserver: публичный API НЕ предоставляет
 *   хука на разрыв соединения клиентом (нет addCloseListener / onClientDisconnect).
 *   Поэтому сервер ограничивает работу запроса двумя механизмами:
 *   1) withTimeout(deadline) из CR-06 — надёжный upper-bound (28 с),
 *      срабатывает всегда, даже если клиент исчез без TCP RST.
 *   2) IOException при записи ответа в закрытый сокет — ловится в respond()
 *      и логируется; к этому моменту handler уже вернул ответ и upstream
 *      работы не осталось, поэтому cancellation был бы no-op.
 *   Для мгновенного обнаружения disconnect в момент чтения тела или между
 *   retry пришлось бы лезть во внутренний API sun.net.httpserver или
 *   менять HTTP-слой; сознательно не делаем этого — deadline-граница
 *   является детерминированной гарантией, что сервер не жжёт провайдера
 *   вечно после исчезновения клиента.
 */
private suspend fun handleExchange(
    exchange: HttpExchange,
    handler: OmnixApiHandler,
    proxySecurity: ProxyRequestSecurity,
    config: ServerConfig,
    logger: StructuredLogger
) {
    fun respond(status: Int, body: String, headers: Map<String, String> = emptyMap(), binary: ByteArray? = null) {
        try {
            val bytes = binary ?: body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
            headers.forEach { (k, v) -> exchange.responseHeaders.set(k, v) }
            if (exchange.requestMethod == "HEAD") {
                exchange.sendResponseHeaders(status, -1)
            } else {
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        } catch (t: Throwable) {
            logger.warn("failed to write response", "error" to t.javaClass.simpleName)
        }
    }

    try {
        val requestHeaders = exchange.requestHeaders.entries.associate { (name, values) ->
            name to values.joinToString(",")
        }

        when (val origin = proxySecurity.resolve(
            peerAddress = exchange.remoteAddress.address.hostAddress,
            path = exchange.requestURI.path,
            headers = requestHeaders
        )) {
            is RequestOriginResult.Rejected -> {
                respond(
                    origin.status,
                    """{"success":false,"error":{"code":"${origin.code}","message":"Secure transport required","requestId":"-"}}""",
                    mapOf("Cache-Control" to "no-store")
                )
                return
            }
            is RequestOriginResult.Accepted -> {
                // Распознаванию речи нужна фраза целиком (до ~30 с WAV в base64).
                val maxBody = if (exchange.requestURI.path == OmnixApiHandler.PATH_STT) {
                    config.validation.maxSttBodyBytes
                } else if (exchange.requestURI.path == OmnixApiHandler.PATH_EXECUTE) {
                    // Чат с картинками: тело больше обычного; без картинок
                    // обработчик всё равно отклонит всё, что выше maxBodyBytes.
                    config.validation.maxExecuteBodyBytes()
                } else {
                    config.validation.maxBodyBytes
                }

                // CR-06: эффективный deadline — min серверного бюджета и
                // клиентского X-Request-Deadline (epoch ms). Клиентский
                // deadline НЕ может удлинять обработку; только укорачивать.
                val startMs = System.currentTimeMillis()
                val clientDeadlineMs = requestHeaders[X_REQUEST_DEADLINE_HEADER]
                    ?.toLongOrNull()
                val effectiveDeadlineMs = when {
                    clientDeadlineMs == null -> SERVER_REQUEST_DEADLINE_MS
                    else -> minOf(SERVER_REQUEST_DEADLINE_MS, clientDeadlineMs - startMs)
                        .coerceAtLeast(1L)
                }
                val mayCarryFiles = exchange.requestURI.path == OmnixApiHandler.PATH_EXECUTE

                val rawBody = try {
                    withTimeout(if (mayCarryFiles) UPLOAD_LIMIT_MS else effectiveDeadlineMs) {
                        exchange.requestBody.readNBytes((maxBody + 1).toInt())
                    }
                } catch (_: TimeoutCancellationException) {
                    logger.warn("request deadline exceeded while reading body")
                    respond(
                        504,
                        """{"success":false,"error":{"code":"PROVIDER_TIMEOUT","message":"Request timed out","requestId":"-"}}""",
                        mapOf("Cache-Control" to "no-store")
                    )
                    return
                }

                // Фото по медленной сети шло 14 с, и на ответ ИИ почти не оставалось времени (24.12):
                // срок ответа считаем с момента, когда вопрос получен целиком.
                val deadlineEpochMs =
                    (if (mayCarryFiles) System.currentTimeMillis() else startMs) + effectiveDeadlineMs

                val ctx = HttpRequestContext(
                    method = exchange.requestMethod,
                    path = exchange.requestURI.path,
                    rawQuery = exchange.requestURI.rawQuery,
                    authorizationHeader = exchange.requestHeaders.getFirst("Authorization"),
                    body = String(rawBody, StandardCharsets.UTF_8),
                    contentLength = maxOf(
                        exchange.requestHeaders.getFirst("Content-Length")?.toLongOrNull() ?: rawBody.size.toLong(),
                        rawBody.size.toLong()
                    ),
                    headers = requestHeaders,
                    remoteAddress = origin.origin.clientAddress,
                    scheme = origin.origin.scheme,
                    host = origin.origin.host,
                    viaTrustedProxy = origin.origin.viaTrustedProxy,
                    deadlineEpochMs = deadlineEpochMs
                )
                val handlerBudgetMs = (deadlineEpochMs - System.currentTimeMillis()).coerceAtLeast(1L)
                val response = try {
                    withTimeout(handlerBudgetMs) {
                        handler.handle(ctx)
                    }
                } catch (_: TimeoutCancellationException) {
                    logger.warn("request deadline exceeded", "path" to ctx.path)
                    HttpResponseContext(
                        status = 504,
                        body = """{"success":false,"error":{"code":"PROVIDER_TIMEOUT","message":"Request timed out","requestId":"-"}}""",
                        headers = mapOf("Cache-Control" to "no-store")
                    )
                }
                respond(response.status, response.body, response.headers, response.bytes)
            }
        }
    } catch (_: kotlinx.coroutines.CancellationException) {
        // Клиент отвалился или мы сами отменили — не пишем ответ.
        logger.info("request cancelled by client or shutdown")
    } catch (e: Throwable) {
        if (com.omnix.server.http.RequestBulkheads.isDatabaseOverload(e)) {
            // Пул соединений БД исчерпан: честный 503 вместо «внутренней ошибки».
            logger.warn("database pool exhausted", "path" to exchange.requestURI.path)
            val busy = com.omnix.server.http.RequestBulkheads.busyResponse(DB_BUSY_RETRY_AFTER_SECONDS)
            runCatching { respond(busy.status, busy.body, busy.headers) }
            return
        }
        logger.error("unhandled request failure", "error" to e.javaClass.simpleName)
        runCatching {
            respond(
                500,
                """{"success":false,"error":{"code":"INTERNAL_ERROR","message":"Internal server error","requestId":"-"}}"""
            )
        }
    } finally {
        runCatching { exchange.close() }
    }
}

// ---------------------------------------------------------------------------
// CR-06: единый сквозной deadline на всю обработку запроса.
//
// Серверный per-request deadline = 28 секунд (оставляем 2 секунды запас, чтобы
// успеть вернуть 504 до того, как у клиента истечёт callTimeout).
//
// Клиентский callTimeout = 30 секунд (OmnixApiClient.CALL_TIMEOUT_SECONDS)
// — даёт 2 секунды на отправку тела 504. Клиент может передать более ранний
// wall-clock deadline через заголовок X-Request-Deadline (epoch ms);
// сервер применяет min(server-deadline, client-deadline) как эффективный
// бюджет и не тратит время на провайдера, чей per-provider timeout не
// укладывается в оставшийся бюджет.
// ---------------------------------------------------------------------------
private const val SERVER_REQUEST_DEADLINE_MS = 28_000L
private const val X_REQUEST_DEADLINE_HEADER = "X-Request-Deadline"

/** Сколько ждать сам вопрос с фото; то же число — в sun.net.httpserver.maxReqTime (server/build.gradle.kts). */
private const val UPLOAD_LIMIT_MS = 60_000L
private const val HEALTH_RESPONSE_CACHE_MS = 2_000L
private const val DB_BUSY_RETRY_AFTER_SECONDS = 5

fun main() {
    val config = ServerConfig.fromEnv()
    val logger = ConsoleStructuredLogger()

    if (config.staticClientTokens.isEmpty()) {
        logger.error(
            "no client tokens configured; every request will be rejected with 401",
            "hint" to "set OMNIX_CLIENT_TOKENS=token:clientId"
        )
    }

    val configuredProviders = config.providers.filter { it.enabled && it.hasKey }
    if (configuredProviders.isEmpty()) {
        logger.error(
            "no AI provider configured; all requests will fail",
            "hint" to "set GROQ_API_KEY / GEMINI_API_KEY / OPENROUTER_API_KEY / ANTHROPIC_API_KEY"
        )
    } else {
        logger.info(
            "providers configured",
            "providers" to configuredProviders.joinToString("|") { it.id.name }
        )

        // CR-06 / P1-7: worst-case бюджет маршрутизации против серверного
        // deadline. Пример-конфиг или ручные env-значения могут превысить
        // дедлайн (клиент с callTimeout=30s не дождётся ответа) — предупреждаем
        // на старте, а не диагностируем это по жалобам на таймауты.
        val maxRequestTimeoutMs = configuredProviders.maxOf { it.requestTimeoutMs }
        val policy = config.executionPolicy
        val retryBudget = policy.maxProviderAttempts * policy.maxRetriesPerProvider
        val worstCaseMs =
            policy.maxProviderAttempts * maxRequestTimeoutMs +
                retryBudget * (maxRequestTimeoutMs + policy.retryBackoffMs)
        if (worstCaseMs > SERVER_REQUEST_DEADLINE_MS) {
            logger.warn(
                "provider timeout budget exceeds request deadline",
                "worstCaseMs" to worstCaseMs.toString(),
                "deadlineMs" to SERVER_REQUEST_DEADLINE_MS.toString(),
                "maxProviderAttempts" to policy.maxProviderAttempts.toString(),
                "maxRetriesPerProvider" to policy.maxRetriesPerProvider.toString(),
                "maxProviderRequestTimeoutMs" to maxRequestTimeoutMs.toString(),
                "hint" to "lower *_REQUEST_TIMEOUT_MS / MAX_PROVIDER_ATTEMPTS / MAX_RETRIES_PER_PROVIDER"
            )
        }
    }

    // C-01: buildResources() собирает ВСЕ JVM-long ресурсы (handler + DB +
    // usage tracker + instance guard), чтобы shutdown hook мог их корректно
    // закрыть. До этого dataSource/usageTracker/instanceGuard оставались
    // локальными переменными buildHandler() и были недоступны из main().
    val resources = ServerBootstrap.buildResources(config)

    // bindServer() создаёт HttpServer, тред-пулы, скоупы и регистрирует все
    // контексты (/v1/health + /), вычисляет maxInFlight и пишет лог о нём.
    // Возвращает AutoCloseable хэндл с тем же shutdown-порядком, что и JVM
    // shutdown hook — это единый источник истины для остановки
    // (используется main() и интеграционными тестами).
    val running = ServerBootstrap.bindServer(config, resources)

    // JVM shutdown hook делегирует в RunningServer.close() — тот же самый
    // порядок остановки, что и в тестах. Это исключает рассинхрон, когда
    // shutdown hook что-то забывает закрыть или делает это в неверном порядке.
    Runtime.getRuntime().addShutdownHook(Thread {
        logger.info("shutting down")
        runCatching { running.close() }
    })

    logger.info(
        "OMNIX API started",
        "environment" to config.deployment.environment.name,
        "bindHost" to config.deployment.bindHost,
        "port" to running.localPort.toString()
    )
    // server.start() уже вызван внутри bindServer(); поток main() паркуется
    // на ожидании завершения JVM (shutdown hook закроет running).
    Thread.currentThread().join()
}

/** Чат, речь и перевод тратят один дневной предел. */
private val AI_DAY_SCOPES = setOf("ai_execute", "ai_translator")

/**
 * Распознавание речи: Groq (по умолчанию) и/или Gemini, порядок и запасной
 * вариант из STT_PROVIDERS ("groq", "groq,gemini", "gemini,groq"). Идёт мимо
 * ProviderManager. Модель Gemini: STT_GEMINI_MODEL, иначе GEMINI_MODEL.
 */
private fun buildSpeechToText(
    config: ServerConfig,
    transport: com.omnix.server.provider.HttpTransport,
    logger: StructuredLogger
): com.omnix.server.stt.SpeechToText? {
    fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }
    val available = buildMap<String, com.omnix.server.stt.SpeechToText> {
        config.providers
            .firstOrNull { it.id == com.omnix.server.provider.ProviderId.GROQ && it.enabled }
            ?.apiKey?.takeIf { it.isNotBlank() }
            ?.let { key ->
                put(
                    "groq",
                    com.omnix.server.stt.GroqWhisperSpeechToText(
                        transport = transport,
                        apiKey = key,
                        model = env("GROQ_STT_MODEL")
                            ?: com.omnix.server.stt.GroqWhisperSpeechToText.DEFAULT_MODEL
                    )
                )
            }
        config.providers
            .firstOrNull { it.id == com.omnix.server.provider.ProviderId.GEMINI && it.enabled }
            ?.takeIf { it.apiKeys.any { key -> key.isNotBlank() } }
            ?.let { gemini ->
                put(
                    "gemini",
                    com.omnix.server.stt.GeminiSpeechToText(
                        transport = transport,
                        keys = com.omnix.server.provider.ApiKeyPool(gemini.apiKeys),
                        model = env("STT_GEMINI_MODEL") ?: gemini.model,
                        baseUrl = gemini.baseUrl
                    )
                )
            }
    }
    return com.omnix.server.stt.ChainedSpeechToText.fromConfig(env("STT_PROVIDERS"), available, logger)
}

/** Музыка (/v1/music/…): без YANDEX_MUSIC_TOKEN — null, телефон играет второй каталог. */
private fun buildMusicCatalog(
    config: ServerConfig,
    transport: com.omnix.server.provider.HttpTransport,
    logger: StructuredLogger
): com.omnix.server.music.MusicCatalog? {
    val key = config.yandexMusicKey
    // Иначе опечатка при вставке ключа выглядела бы как «ключа нет». Сам ключ в журнал не идёт.
    if (key == null && !System.getenv("YANDEX_MUSIC_TOKEN").isNullOrBlank()) {
        logger.warn("music is off: YANDEX_MUSIC_TOKEN has unexpected characters")
    }
    return key?.let { com.omnix.server.music.YandexMusicCatalog(transport, it) }
}

/** Голос для колонки (/v1/station/speak): без VOICE_URL — null, колонка говорит другим голосом. */
private fun buildStationVoice(logger: StructuredLogger): com.omnix.server.station.StationVoice? {
    val raw = System.getenv("VOICE_URL")?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val url = com.omnix.server.station.SidecarStationVoice.internalUrl(raw)
    if (url == null) logger.warn("station voice is off: VOICE_URL is not an internal http address")
    return url?.let { com.omnix.server.station.SidecarStationVoice(it) }
}

/**
 * Веб-поиск (/v1/search): Serper (SERPER_API_KEY), Brave (BRAVE_SEARCH_API_KEY) и/или Gemini с Google
 * Search grounding (GEMINI_API_KEY), порядок и запасной вариант из
 * SEARCH_PROVIDERS ("serper,brave,gemini" по умолчанию). Нет ни одного ключа: null,
 * эндпоинт отвечает SEARCH_UNAVAILABLE. Модель Gemini: SEARCH_GEMINI_MODEL.
 */
private fun buildSearchProvider(
    config: ServerConfig,
    transport: com.omnix.server.provider.HttpTransport,
    logger: StructuredLogger
): com.omnix.server.search.SearchProvider? {
    fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }
    val available = buildMap<String, com.omnix.server.search.SearchProvider> {
        env("SERPER_API_KEY")?.let { key ->
            put("serper", com.omnix.server.search.SerperSearchProvider(transport = transport, apiKey = key.trim()))
        }
        env("BRAVE_SEARCH_API_KEY")?.let { key ->
            put("brave", com.omnix.server.search.BraveSearchProvider(transport = transport, apiKey = key.trim()))
        }
        config.providers
            .firstOrNull { it.id == com.omnix.server.provider.ProviderId.GEMINI && it.enabled }
            ?.takeIf { it.apiKeys.any { key -> key.isNotBlank() } }
            ?.let { gemini ->
                put(
                    "gemini",
                    com.omnix.server.search.GeminiGroundedSearchProvider(
                        transport = transport,
                        keys = com.omnix.server.provider.ApiKeyPool(gemini.apiKeys),
                        model = env("SEARCH_GEMINI_MODEL")
                            ?: com.omnix.server.search.GeminiGroundedSearchProvider.DEFAULT_MODEL,
                        baseUrl = gemini.baseUrl
                    )
                )
            }
    }
    val chain = com.omnix.server.search.ChainedSearchProvider.fromConfig(env("SEARCH_PROVIDERS"), available, logger)
        ?: return null
    // Одинаковые запросы не оплачиваем повторно (SEARCH_CACHE_TTL_HOURS, 0 = без кэша).
    val ttlHours = env("SEARCH_CACHE_TTL_HOURS")?.toLongOrNull() ?: 12L
    val cached = if (ttlHours > 0) {
        com.omnix.server.search.CachedSearchProvider(chain, ttlMillis = ttlHours * 60 * 60 * 1000)
    } else {
        chain
    }
    // Пересказ стоит снаружи кэша: если модель один раз не успела, отрывки не застрянут в нём на полдня.
    val gemini = config.providers
        .firstOrNull { it.id == com.omnix.server.provider.ProviderId.GEMINI && it.enabled }
        ?.takeIf { it.apiKeys.any { key -> key.isNotBlank() } }
        ?: return cached
    return com.omnix.server.search.RetellingSearchProvider(
        delegate = cached,
        transport = transport,
        keys = com.omnix.server.provider.ApiKeyPool(gemini.apiKeys),
        model = config.generation.freeTierGeminiModel ?: gemini.model,
        baseUrl = gemini.baseUrl,
        logger = logger
    )
}
