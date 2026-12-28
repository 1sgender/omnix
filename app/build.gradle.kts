import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
    jacoco
}

fun validatedApiUrl(name: String, value: String, allowHttp: Boolean): String {
    val uri = URI(value)
    require(uri.isAbsolute && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null &&
        (uri.path.isNullOrEmpty() || uri.path == "/")) {
        "$name must be an absolute origin without credentials/path/query/fragment"
    }
    require(uri.scheme == "https" || (allowHttp && uri.scheme == "http")) {
        "$name must use HTTPS${if (allowHttp) " or explicitly allowed local HTTP" else ""}"
    }
    if (uri.scheme == "http") {
        require(uri.host in setOf("localhost", "127.0.0.1", "10.0.2.2")) {
            "$name may use cleartext only for an explicit local development host"
        }
    }
    return value.trimEnd('/')
}

fun quoted(value: String): String = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

val devApiUrl = validatedApiUrl(
    "OMNIX_DEV_API_BASE_URL",
    providers.gradleProperty("OMNIX_DEV_API_BASE_URL").orElse("http://10.0.2.2:8080").get(),
    allowHttp = true
)
val stagingApiUrl = validatedApiUrl(
    "OMNIX_STAGING_API_BASE_URL",
    providers.gradleProperty("OMNIX_STAGING_API_BASE_URL")
        .orElse("https://omnix.144.31.14.236.sslip.io").get(),
    allowHttp = false
)
val productionApiUrl = "https://api.omnix.ai"
require(stagingApiUrl != productionApiUrl) { "Staging and production API origins must differ" }

// ============================================================================
// Release signing (P0-1).
//
// Значения берутся из ОДНОГО из двух источников (первый непустой выигрывает):
//   1. keystore.properties в корне проекта (в .gitignore, только локально):
//        storeFile=/absolute/path/omnix-release.jks
//        storePassword=...
//        keyAlias=omnix
//        keyPassword=...
//   2. переменные окружения CI:
//        OMNIX_SIGNING_STORE_FILE / OMNIX_SIGNING_STORE_PASSWORD /
//        OMNIX_SIGNING_KEY_ALIAS  / OMNIX_SIGNING_KEY_PASSWORD
//
// Если конфигурация отсутствует — release-сборка остаётся НЕподписанной, но
// release-пайплайн (см. .github/workflows/release.yml, OMNIX_REQUIRE_SIGNED_RELEASE)
// обязан провалиться в этом случае. Локальные smoke-сборки при этом не ломаются.
// Keystore НИКОГДА не коммитится (*.jks/*.keystore в .gitignore).
// ============================================================================
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun signingValue(propertiesKey: String, envName: String): String? =
    keystoreProperties.getProperty(propertiesKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("storeFile", "OMNIX_SIGNING_STORE_FILE")
val releaseStorePassword = signingValue("storePassword", "OMNIX_SIGNING_STORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "OMNIX_SIGNING_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "OMNIX_SIGNING_KEY_PASSWORD")
val releaseSigningConfigured =
    listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
        .all { it != null }
val requireSignedRelease =
    System.getenv("OMNIX_REQUIRE_SIGNED_RELEASE") == "true"

if (requireSignedRelease && !releaseSigningConfigured) {
    throw GradleException(
        "OMNIX_REQUIRE_SIGNED_RELEASE=true, но signing-конфигурация не найдена. " +
            "Задайте keystore.properties или OMNIX_SIGNING_* переменные окружения " +
            "(см. docs/RELEASE.md)."
    )
}

// Экспорт схем Room в app/schemas — обязательно для миграций и MigrationTestHelper
// (см. OmnixMigrations.kt, пункт аудита #7).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

android {
    namespace = "com.omnix.assistant"
    compileSdk = 34

    // Play Asset Delivery: 521 МБ LLM в install-time паке (см. assetpacks/).
    // APK-сборки пак не включают — там работает сетевая докачка.
    assetPacks += listOf(":assetpacks:localmodel")

    defaultConfig {
        applicationId = "com.omnix.assistant"
        minSdk = 29
        targetSdk = 34
        // OTA-сравнение версий: CI передаёт -POMNIX_VERSION_CODE=<run_number>
        // (монотонно растёт внутри release-пайплайна). Локально — 1.
        versionCode = (findProperty("OMNIX_VERSION_CODE") as String?)?.toIntOrNull() ?: 1
        versionName = "0.2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // Встроенная ссылка VPN (core/network/road). Приходит только из секрета релиза и по умолчанию
        // пустая: APK лежит в открытом доступе, и ссылку из него сможет достать любой.
        buildConfigField("String", "OMNIX_ROAD_LINK", quoted(System.getenv("OMNIX_ROAD_LINK").orEmpty().trim()))

        // Этап 2: MediaPipe поставляет нативные библиотеки для 4 ABI
        // (arm64-v8a 26 МБ, armeabi-v7a 19 МБ, x86 32 МБ, x86_64 29 МБ).
        // Исключаем x86 — 32-битных x86-устройств и эмуляторов практически
        // не осталось; x86_64 оставляем ради эмулятора на CI/разработке.
        // Релизная сборка (APK для телефонов) — только arm64-v8a: так APK
        // заметно меньше. Отладочная и тестовая сборки (эмулятор x86_64 на CI)
        // остаются с тремя ABI.
        val releaseOnly = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
        ndk {
            abiFilters += if (releaseOnly) {
                listOf("arm64-v8a")
            } else {
                listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }
    }

    // MigrationTestHelper reads exported schemas from the instrumentation APK.
    // Only the authentic v5 schema is packaged; historical schemas are never fabricated.
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }

    flavorDimensions += "environment"
    productFlavors {
        create("dev") {
            dimension = "environment"
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            buildConfigField("String", "OMNIX_API_BASE_URL", quoted(devApiUrl))
            buildConfigField("String", "OMNIX_LICENSE_BASE_URL", quoted(devApiUrl))
            buildConfigField("boolean", "ALLOW_CLEARTEXT_BACKEND", (devApiUrl.startsWith("http://")).toString())
            // Near-miss захват (данные v0.2) — только в dev/staging; в prod
            // запись аудио не существует ни при каких настройках.
            buildConfigField("boolean", "NEAR_MISS_CAPTURE_ENABLED", "true")
            manifestPlaceholders["appLabel"] = "OMNIX Dev"
        }
        create("staging") {
            dimension = "environment"
            applicationIdSuffix = ".staging"
            versionNameSuffix = "-staging"
            buildConfigField("String", "OMNIX_API_BASE_URL", quoted(stagingApiUrl))
            buildConfigField("String", "OMNIX_LICENSE_BASE_URL", quoted(stagingApiUrl))
            buildConfigField("boolean", "ALLOW_CLEARTEXT_BACKEND", "false")
            buildConfigField("boolean", "NEAR_MISS_CAPTURE_ENABLED", "true")
            manifestPlaceholders["appLabel"] = "OMNIX Staging"
        }
        create("prod") {
            dimension = "environment"
            buildConfigField("String", "OMNIX_API_BASE_URL", quoted(productionApiUrl))
            buildConfigField("String", "OMNIX_LICENSE_BASE_URL", quoted(productionApiUrl))
            buildConfigField("boolean", "ALLOW_CLEARTEXT_BACKEND", "false")
            buildConfigField("boolean", "NEAR_MISS_CAPTURE_ENABLED", "false")
            manifestPlaceholders["appLabel"] = "OMNIX"
        }
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
            // JVM coverage is available without a device. Instrumented coverage
            // is generated by create<Flavor>DebugCoverageReport on a real target.
            enableUnitTestCoverage = true
            enableAndroidTestCoverage = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = libs.versions.composeCompiler.get()
    }

    testOptions {
        unitTests {
            // android.util.Log и прочие android.jar-заглушки возвращают значения
            // по умолчанию вместо выброса "not mocked" в чистых JVM-тестах.
            isReturnDefaultValues = true
        }
    }

    testCoverage {
        jacocoVersion = "0.8.11"
    }

    // Lint blocks every new deterministic Android warning/error. Dependency
    // recency is enforced separately by Dependabot, dependency review, locks,
    // verification metadata and Trivy because lint's remote "latest available"
    // metadata is environment-dependent and cannot form a reproducible baseline.
    lint {
        warningsAsErrors = true
        baseline = file("lint-baseline.xml")
        abortOnError = true
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi")
    }

    // Язык выбирают в самом приложении (на Android 10–12 иначе нельзя), поэтому
    // все шесть языков обязаны быть на телефоне: магазин по умолчанию отдаёт
    // только язык системы, и выбранный остался бы без перевода.
    bundle {
        language {
            enableSplit = false
        }
    }

    // Встроенные офлайн-модели (assets/bundled-models/*.zip) уже сжаты: второй раз не сжимаем.
    androidResources {
        noCompress += "zip"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // x86 в APK не попадает (abiFilters выше), а sherpa-onnx и
            // onnxruntime-android оба кладут lib/x86/libonnxruntime.so —
            // слияние нативных библиотек падало на дубле.
            excludes += "lib/x86/**"
        }
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    parallel = true
    basePath = rootProject.projectDir.absolutePath
    config.setFrom(rootProject.files("config/detekt/detekt.yml"))
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    jvmTarget = "17"
    exclude("**/build/**", "**/generated/**")
    reports {
        html.required.set(true)
        xml.required.set(true)
        sarif.required.set(true)
        txt.required.set(false)
    }
}

extensions.configure<org.gradle.testing.jacoco.plugins.JacocoPluginExtension> {
    toolVersion = "0.8.11"
}

tasks.withType<Test>().configureEach {
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

val jacocoGeneratedCodeExcludes = listOf(
    "**/R.class",
    "**/R\$*.class",
    "**/BuildConfig.*",
    "**/Manifest*.*",
    "dagger/hilt/**",
    "hilt_aggregated_deps/**",
    "**/Dagger*.*",
    "**/*_Factory.*",
    "**/*_MembersInjector.*",
    "**/*_ComponentTreeDeps.*",
    "**/*_HiltComponents*.*",
    "**/*_HiltModules*.*",
    "**/Hilt_*.*",
    "**/*_Impl.*",
    "**/*\$Companion\$CREATOR*.*",
    "**/*\$\$serializer.*"
)

val jacocoDevDebugReport = tasks.register<org.gradle.testing.jacoco.tasks.JacocoReport>("jacocoDevDebugUnitTestReport") {
    group = "verification"
    description = "Runs devDebug JVM tests and creates JaCoCo XML/HTML/CSV reports."
    dependsOn("testDevDebugUnitTest")

    executionData.from(
        layout.buildDirectory.file(
            "outputs/unit_test_code_coverage/devDebugUnitTest/testDevDebugUnitTest.exec"
        )
    )
    sourceDirectories.from(files("src/main/java", "src/main/kotlin"))
    classDirectories.from(
        files(
            fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/devDebug")) {
                exclude(jacocoGeneratedCodeExcludes)
            },
            fileTree(
                layout.buildDirectory.dir(
                    "intermediates/javac/devDebug/compileDevDebugJavaWithJavac/classes"
                )
            ) {
                exclude(jacocoGeneratedCodeExcludes)
            }
        )
    )
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(true)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/devDebug/jacoco.xml"))
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/devDebug/html"))
        csv.outputLocation.set(layout.buildDirectory.file("reports/jacoco/devDebug/jacoco.csv"))
    }
}

tasks.register<org.gradle.testing.jacoco.tasks.JacocoCoverageVerification>(
    "jacocoDevDebugCoverageVerification"
) {
    group = "verification"
    description = "Rejects regression below the reviewed Phase 3 JVM coverage floor."
    dependsOn(jacocoDevDebugReport)
    executionData.from(jacocoDevDebugReport.map { it.executionData })
    classDirectories.from(jacocoDevDebugReport.map { it.classDirectories })
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.24".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                value = "COVEREDRATIO"
                minimum = "0.20".toBigDecimal()
            }
        }
    }
}

configurations.configureEach {
    if (!name.startsWith("detekt")) {
        // Kotlin 1.9 JVM/Android classes come from kotlin-stdlib. The legacy
        // common metadata artifact has no Android runtime variant; retaining it
        // makes AGP lint's artifact view disagree with strict dependency locks.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-common")
    }

    resolutionStrategy.eachDependency {
        when {
            !this@configureEach.name.startsWith("detekt") &&
                requested.group == "org.jetbrains.kotlin" &&
                requested.name.startsWith("kotlin-stdlib") -> {
                useVersion("1.9.24")
                because("production and test classpaths must match the Kotlin 1.9.24 compiler metadata")
            }
            !this@configureEach.name.startsWith("detekt") &&
                requested.group == "org.jetbrains.kotlinx" &&
                requested.name.startsWith("kotlinx-coroutines") -> {
                useVersion("1.8.1")
                because("last reviewed coroutines line compatible with Kotlin 1.9.24")
            }
            requested.group == "androidx.compose.ui" &&
                requested.name.startsWith("ui-test") -> {
                useVersion("1.6.8")
                because("Compose UI tests must stay aligned with the Kotlin 1.9 Compose runtime")
            }
            requested.group == "io.netty" -> {
                useVersion("4.1.137.Final")
                because("security floor for 2025/2026 Netty codec and TLS CVEs")
            }
            requested.group == "com.google.protobuf" && requested.name == "protobuf-java" -> {
                useVersion("3.25.5")
                because("fix CVE-2024-7254 in Android test/build tooling")
            }
            requested.group == "com.google.protobuf" && requested.name == "protobuf-javalite" -> {
                useVersion("4.28.2")
                because("fix CVE-2024-7254 in MediaPipe runtime dependencies")
            }
            requested.group == "commons-io" && requested.name == "commons-io" -> {
                useVersion("2.14.0")
                because("fix CVE-2024-47554 in Android test tooling")
            }
            requested.group == "com.google.guava" && requested.name == "guava" -> {
                useVersion("33.7.2-android")
                because("remove CVE-2023-2976, CVE-2020-8908 and CVE-2026-102554 from Android tooling")
            }
        }
    }
}

/**
 * Скачивает файл и сверяет SHA-256. Бинарники движка фразы вызова (AAR
 * sherpa-onnx, русская модель) не хранятся в публичном репозитории; файловые
 * зависимости не проходят Gradle dependency verification, поэтому хэш
 * проверяется здесь: подменённый файл валит сборку.
 */
abstract class DownloadVerified : DefaultTask() {
    @get:Input
    abstract val url: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun download() {
        val dest = output.get().asFile
        if (dest.isFile && sha256Of(dest) == sha256.get()) return
        dest.parentFile.mkdirs()
        val part = File(dest.path + ".part")
        var lastError: Exception? = null
        repeat(DOWNLOAD_ATTEMPTS) { attempt ->
            try {
                URI(url.get()).toURL().openStream().use { input ->
                    part.outputStream().use { input.copyTo(it) }
                }
                val actual = sha256Of(part)
                if (actual != sha256.get()) {
                    part.delete()
                    throw GradleException("SHA-256 mismatch for ${url.get()}: got $actual, want ${sha256.get()}")
                }
                dest.delete()
                if (!part.renameTo(dest)) throw GradleException("cannot move download into $dest")
                return
            } catch (e: GradleException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                logger.warn("download attempt ${attempt + 1} failed: ${url.get()}: ${e.message}")
                Thread.sleep(RETRY_PAUSE_MS * (attempt + 1))
            }
        }
        throw GradleException("download failed: ${url.get()}", lastError)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val DOWNLOAD_ATTEMPTS = 4
        const val RETRY_PAUSE_MS = 3_000L
    }
}

/**
 * Фильтр языка синхронного перевода (встроенный, решение владельца 2026-11-26): из архива
 * Whisper tiny берутся только int8-кодер и декодер, в assets/langid.
 */
abstract class ExtractLangIdModel : DefaultTask() {
    @get:InputFile
    abstract val archive: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun extract() {
        fs.sync {
            from(archives.tarTree(archives.bzip2(archive.get().asFile))) {
                include("*/tiny-encoder.int8.onnx", "*/tiny-decoder.int8.onnx")
                eachFile { path = "langid/$name" }
            }
            includeEmptyDirs = false
            into(outputDir)
        }
    }
}

/** Достаёт из архива модели только то, что нужно приложению, в assets/wakeword/phrase. */
abstract class ExtractWakePhraseModel : DefaultTask() {
    @get:InputFile
    abstract val archive: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun extract() {
        fs.sync {
            from(archives.tarTree(archives.bzip2(archive.get().asFile))) {
                include("*/encoder.int8.onnx", "*/decoder.onnx", "*/joiner.int8.onnx", "*/tokens.txt")
                eachFile { path = "wakeword/phrase/$name" }
            }
            includeEmptyDirs = false
            into(outputDir)
        }
    }
}

// Фраза вызова «Окей, Омни» (решение 2026-10-22): sherpa-onnx keyword spotter
// (k2-fsa/sherpa-onnx, Apache-2.0; onnxruntime влинкован статически, поэтому
// не конфликтует с onnxruntime-android) и русская потоковая модель Vosk
// small-streaming-ru (alphacep, Apache-2.0). Хэши — из GitHub release API.
val sherpaOnnxVersion = "1.13.8"
val downloadSherpaOnnx = tasks.register<DownloadVerified>("downloadSherpaOnnx") {
    url.set(
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/" +
            "sherpa-onnx-static-link-onnxruntime-$sherpaOnnxVersion.aar"
    )
    sha256.set("b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471")
    output.set(layout.buildDirectory.file("third-party/sherpa-onnx-static-link-onnxruntime-$sherpaOnnxVersion.aar"))
}
val downloadWakePhraseModel = tasks.register<DownloadVerified>("downloadWakePhraseModel") {
    url.set(
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16.tar.bz2"
    )
    sha256.set("6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8")
    output.set(layout.buildDirectory.file("third-party/wake-phrase-ru-vosk-int8-2025-08-16.tar.bz2"))
}
// Фильтр языка синхронного перевода: Whisper tiny (OpenAI, MIT) в ONNX int8 от sherpa-onnx
// (Apache-2.0), только определение языка. Хэш архива сверен с загруженным релизом.
val downloadLangIdModel = tasks.register<DownloadVerified>("downloadLangIdModel") {
    url.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2")
    sha256.set("c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1")
    output.set(layout.buildDirectory.file("third-party/sherpa-onnx-whisper-tiny.tar.bz2"))
}

/**
 * Путь OMNIX к серверу через VPN (native/road): модуль VPN из YaJarvis (MIT, закреплённая версия),
 * собранный из исходников. Одна сборка на все варианты, по одной папке на архитектуру.
 */
@CacheableTask
abstract class BuildRoad : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: DirectoryProperty

    @get:Input
    abstract val abis: ListProperty<String>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @get:Inject
    abstract val fs: FileSystemOperations

    @TaskAction
    fun build() {
        fs.delete { delete(output) }
        exec.exec {
            commandLine("bash", source.file("build.sh").get().asFile.path, "android", output.get().asFile.path)
            args(abis.get())
        }
    }
}

/** Библиотеки пути в папку варианта: одну и ту же папку Android двум вариантам не отдаёт. */
abstract class CopyRoad : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @TaskAction
    fun copy() {
        fs.sync {
            from(libraries)
            into(outputDir)
        }
    }
}

val buildRoad = tasks.register<BuildRoad>("buildRoad") {
    source.set(rootProject.layout.projectDirectory.dir("native/road"))
    abis.set(android.defaultConfig.ndk.abiFilters)
    output.set(layout.buildDirectory.dir("third-party/road"))
}

// Нужны Rust и Linux, поэтому библиотека собирается на CI или с -POMNIX_ROAD=true. Без неё приложение
// работает как прежде: ходит к серверу напрямую и ссылку VPN не предлагает.
val withRoad = providers.environmentVariable("CI").isPresent || providers.gradleProperty("OMNIX_ROAD").isPresent

androidComponents {
    onVariants { variant ->
        if (withRoad) {
            val copyRoad = tasks.register<CopyRoad>("copy${variant.name.replaceFirstChar(Char::uppercase)}Road") {
                libraries.set(buildRoad.flatMap { it.output })
            }
            variant.sources.jniLibs?.addGeneratedSourceDirectory(copyRoad, CopyRoad::outputDir)
        }
        val extractLangId = tasks.register<ExtractLangIdModel>(
            "extract${variant.name.replaceFirstChar(Char::uppercase)}LangIdModel"
        ) {
            archive.set(downloadLangIdModel.flatMap { it.output })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(extractLangId, ExtractLangIdModel::outputDir)
        val extract = tasks.register<ExtractWakePhraseModel>("extract${variant.name.replaceFirstChar(Char::uppercase)}WakePhraseModel") {
            archive.set(downloadWakePhraseModel.flatMap { it.output })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(extract, ExtractWakePhraseModel::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.okhttp.core)
    implementation(libs.okhttp.logging)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    // Перевод на телефоне без интернета — запасной путь переводчика (17.12).
    implementation(libs.mlkit.translate)

    // Этап 2 — Local AI: MediaPipe LLM Inference (on-device Gemma 3 1B).
    // Native libs увеличивают APK: ~26 МБ (arm64-v8a). Сама модель (~529 МБ)
    // в APK НЕ входит — см. docs/LOCAL_AI.md.
    implementation(libs.mediapipe.tasks.genai)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    // H-06: WorkManager для гарантированного reconcile автоматизаций после
    // BOOT_COMPLETED (вместо sendBroadcast на каждый холодный старт процесса).
    implementation(libs.androidx.work.runtime.ktx)

    // Neural wake word: ONNX Runtime для openWakeWord-моделей (assets/wakeword).
    // AAR ~28.5 МБ; POM без транзитивных зависимостей. Модели ~3.7 МБ в APK.
    implementation(libs.onnxruntime.android)

    // Фраза вызова «Окей, Омни»: sherpa-onnx keyword spotter (см. downloadSherpaOnnx).
    // Нативная библиотека со встроенным onnxruntime: ~24 МБ на arm64-v8a.
    implementation(files(downloadSherpaOnnx.flatMap { it.output }).builtBy(downloadSherpaOnnx))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.okhttp.mockwebserver)

    // UI semantics tests run as Android instrumentation; Compose test coverage
    // is merged by createDevDebugCoverageReport when a device is connected.
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Инструментальные тесты (androidTest): миграции Room, критичные потоки.
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
}

// PAD: любая задача, потребляющая asset pack (assetPack*PreBundleTask и др.),
// обязана идти ПОСЛЕ скачивания 521 МБ модели в пак. Потребление происходит
// в :app-тасках, поэтому wiring здесь, а не только в модуле пака. Debug-APK
// assetPack-тасков не запускают — модель тянут только bundle-сборки.
tasks.matching { it.name.contains("assetPack", ignoreCase = true) }.configureEach {
    dependsOn(":assetpacks:localmodel:downloadLocalModel")
}
