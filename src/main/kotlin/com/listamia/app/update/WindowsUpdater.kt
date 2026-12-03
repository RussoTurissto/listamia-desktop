package com.listamia.app.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

object UpdateVersion {
    val DISPLAY: String = requireNotNull(UpdateVersion::class.java.getResourceAsStream("/listamia-version.txt")) {
        "Missing application version resource"
    }.bufferedReader().use { it.readText().trim() }
    val INSTALLER: String = DISPLAY
}

internal data class Version(val major: Int, val minor: Int, val patch: Int, val rc: Int?) : Comparable<Version> {
    override fun compareTo(other: Version): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.rc ?: Int.MAX_VALUE })
    companion object {
        private val pattern = Regex("(0|[1-9][0-9]{0,4})\\.(0|[1-9][0-9]{0,4})\\.(0|[1-9][0-9]{0,4})(?:-rc([1-9][0-9]{0,4}))?")
        fun parse(text: String): Version? {
            val m = pattern.matchEntire(text) ?: return null
            return Version(m.groupValues[1].toInt(), m.groupValues[2].toInt(),
                m.groupValues[3].toInt(), m.groupValues[4].toIntOrNull())
        }
    }
}

internal data class UpdateOffer(
    val version: String, val installer: String, val notes: String,
    val uri: URI, val size: Long, val sha256: String
)
internal data class ReadyUpdate(val offer: UpdateOffer, val path: Path)

internal object ReleasePolicy {
    const val REPOSITORY = "RussoTurissto/listamia-desktop"
    const val API = "https://api.github.com/repos/RussoTurissto/listamia-desktop/releases/latest"
    const val ASSET = "Listamia.exe"
    const val MAX_BYTES = 512L * 1024 * 1024
    private val digestPattern = Regex("[a-fA-F0-9]{64}")
    private val marker = Regex("(?m)^<!-- Listamia-Windows-InstallerVersion: ([0-9.]+) -->\\s*$")

    fun validDigest(value: String) = digestPattern.matches(value)

    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    fun parse(body: String, current: String = UpdateVersion.DISPLAY, installed: String = UpdateVersion.INSTALLER): UpdateOffer? {
        val root = Json.parseToJsonElement(body).jsonObject
        if (root["draft"]?.jsonPrimitive?.booleanOrNull != false ||
            root["prerelease"]?.jsonPrimitive?.booleanOrNull != false) return null
        val tag = root.string("tag_name") ?: error("Отсутствует номер релиза")
        if (!tag.startsWith("v")) return null
        val version = tag.drop(1)
        val candidate = Version.parse(version) ?: return null
        if (candidate.rc != null || candidate <= requireNotNull(Version.parse(current))) return null
        val notes = root.string("body").orEmpty()
        val codes = marker.findAll(notes).toList()
        require(codes.size == 1) { "Не указана техническая версия установщика" }
        val code = codes.single().groupValues[1]
        val technical = requireNotNull(Version.parse(code)) { "Неверная версия установщика" }
        require(technical.rc == null && technical.major <= 255 && technical.minor <= 255 &&
            technical.patch <= 65535 && technical > requireNotNull(Version.parse(installed))) {
            "Установщик не новее установленного приложения"
        }
        val assets = root["assets"]?.jsonArray.orEmpty().map { it.jsonObject }
            .filter { it.string("name") == ASSET }
        require(assets.size == 1) { "Не найден единственный официальный установщик" }
        val asset = assets.single()
        require(asset.string("state") == "uploaded") { "Установщик ещё не опубликован" }
        val size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0L
        require(size in 1_000_000L..MAX_BYTES) { "Недопустимый размер установщика" }
        val digest = asset.string("digest").orEmpty()
        require(digest.startsWith("sha256:") && validDigest(digest.removePrefix("sha256:"))) {
            "Отсутствует контрольная сумма SHA-256"
        }
        val expectedUrl = "https://github.com/" + REPOSITORY + "/releases/download/" + tag + "/" + ASSET
        require(asset.string("browser_download_url") == expectedUrl) { "Недопустимый адрес установщика" }
        return UpdateOffer(version, code, marker.replace(notes, "").trim().take(4000), URI.create(expectedUrl),
            size, digest.removePrefix("sha256:").lowercase())
    }

    fun allowed(uri: URI, metadata: Boolean): Boolean {
        if (uri.scheme != "https" || uri.userInfo != null || uri.fragment != null ||
            uri.port !in listOf(-1,443)) return false
        return if (metadata) uri.toString() == API
        else uri.host in setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com")
    }
}

internal class WindowsUpdater {
    private val publisher = javaClass.getResourceAsStream("/update-publisher.sha256")
        ?.bufferedReader()?.use { it.readText().trim().uppercase() }.orEmpty()
    val signingConfigured get() = ReleasePolicy.validDigest(publisher)

    suspend fun check(): UpdateOffer? = withContext(Dispatchers.IO) {
        val connection = open(URI.create(ReleasePolicy.API), true)
        try {
            if (connection.responseCode == 404) return@withContext null
            require(connection.responseCode == 200) { "GitHub: HTTP " + connection.responseCode }
            val bytes = connection.inputStream.use { it.readNBytes(1024 * 1024 + 1) }
            require(bytes.size <= 1024 * 1024) { "Слишком большой ответ сервера" }
            ReleasePolicy.parse(bytes.toString(Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

    private fun open(initial: URI, metadata: Boolean): HttpURLConnection {
        var uri = initial
        repeat(6) {
            require(ReleasePolicy.allowed(uri, metadata)) { "Небезопасный адрес загрузки" }
            val c = uri.toURL().openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 12_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent","Listamia-Windows/" + UpdateVersion.DISPLAY)
            if (metadata) {
                c.setRequestProperty("Accept","application/vnd.github+json")
                c.setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            }
            try {
                if (c.responseCode !in setOf(301,302,303,307,308)) return c
                val location = c.getHeaderField("Location") ?: error("Пустое перенаправление")
                uri = uri.resolve(location)
            } catch (e: Exception) { c.disconnect(); throw e }
            c.disconnect()
        }
        error("Слишком много перенаправлений")
    }

    suspend fun download(offer: UpdateOffer, onProgress: suspend (Float) -> Unit): ReadyUpdate = withContext(Dispatchers.IO) {
        require(signingConfigured) { "В этой сборке не настроен постоянный сертификат" }
        val root = com.listamia.app.data.DiaryStore.defaultPath().parent.resolve("updates")
        Files.createDirectories(root)
        val directory = Files.createTempDirectory(root, "candidate-")
        val partial = directory.resolve("Listamia.download")
        val target = directory.resolve("Listamia.exe")
        var complete = false
        try {
            val connection = open(offer.uri, false)
            try {
                require(connection.responseCode == 200) { "Ошибка загрузки: HTTP " + connection.responseCode }
                val reported = connection.contentLengthLong
                require(reported == -1L || reported == offer.size) { "Размер файла изменился" }
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                var lastProgress = 0L
                val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(10)
                connection.inputStream.use { input ->
                    Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            require(System.nanoTime() < deadline) { "Истекло время загрузки" }
                            val n = input.read(buffer)
                            if (n < 0) break
                            count += n
                            require(count <= offer.size && count <= ReleasePolicy.MAX_BYTES) { "Размер файла превышен" }
                            output.write(buffer,0,n)
                            digest.update(buffer,0,n)
                            if (count - lastProgress >= 256 * 1024) {
                                lastProgress = count
                                onProgress(count.toFloat() / offer.size)
                            }
                        }
                    }
                }
                require(count == offer.size && hex(digest.digest()) == offer.sha256) { "Контрольная сумма или размер не совпадает" }
            } finally { connection.disconnect() }
            Files.move(partial,target)
            onProgress(1f)
            verify(target,offer)
            complete = true
            ReadyUpdate(offer,target)
        } finally {
            if (!complete) {
                Files.deleteIfExists(partial)
                Files.deleteIfExists(target)
                Files.deleteIfExists(directory)
            }
        }
    }

    fun discard(update: ReadyUpdate) {
        runCatching { Files.deleteIfExists(update.path); Files.deleteIfExists(update.path.parent) }
    }

    private fun process(script: String, path: Path, offer: UpdateOffer): ProcessBuilder {
        require(System.getProperty("os.name").startsWith("Windows",ignoreCase = true)) { "Обновление предназначено для Windows" }
        require(signingConfigured)
        val systemRoot = System.getenv("SystemRoot") ?: error("Не найден Windows")
        val powershell = Path.of(systemRoot,"System32","WindowsPowerShell","v1.0","powershell.exe")
        require(Files.isRegularFile(powershell)) { "Не найден Windows PowerShell" }
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        return ProcessBuilder(powershell.toString(),"-NoLogo","-NoProfile","-NonInteractive","-EncodedCommand",encoded)
            .apply {
                environment()["LISTAMIA_UPDATE_FILE"] = path.toAbsolutePath().toString()
                environment()["LISTAMIA_UPDATE_HASH"] = offer.sha256
                environment()["LISTAMIA_UPDATE_CERT"] = publisher
                environment()["LISTAMIA_UPDATE_PID"] = ProcessHandle.current().pid().toString()
            }
    }

    private fun verify(path: Path, offer: UpdateOffer) {
        val p = process(VERIFY_SCRIPT,path,offer)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            if (!p.waitFor(90,TimeUnit.SECONDS)) error("Истекло время проверки подписи")
            require(p.exitValue() == 0) {
                "Подпись установщика не подтверждена. Проверьте доверие к постоянному сертификату Листамии."
            }
        } finally { if (p.isAlive) p.destroyForcibly() }
    }

    // The helper waits for the diary to close, repeats both checks, then starts the installer.
    // No command line is assembled from release text, and no certificate is installed automatically.
    suspend fun prepareInstall(update: ReadyUpdate) = withContext(Dispatchers.IO) {
        verify(update.path,update.offer)
        process(INSTALL_SCRIPT,update.path,update.offer)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        Unit
    }

    companion object {
        internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        private val verification = """
            ${'$'}ErrorActionPreference = 'Stop'
            function Assert-Update {
                ${'$'}file = ${'$'}env:LISTAMIA_UPDATE_FILE
                if ((Get-FileHash -LiteralPath ${'$'}file -Algorithm SHA256).Hash -ne ${'$'}env:LISTAMIA_UPDATE_HASH) { throw 'Hash mismatch' }
                ${'$'}sig = Get-AuthenticodeSignature -LiteralPath ${'$'}file
                if (${'$'}sig.Status -ne 'Valid' -or -not ${'$'}sig.SignerCertificate -or -not ${'$'}sig.TimeStamperCertificate) { throw 'Untrusted signature or missing timestamp' }
                ${'$'}sha = [Security.Cryptography.SHA256]::Create()
                try { ${'$'}actual = [BitConverter]::ToString(${'$'}sha.ComputeHash(${'$'}sig.SignerCertificate.RawData)).Replace('-','') } finally { ${'$'}sha.Dispose() }
                if (${'$'}actual -ne ${'$'}env:LISTAMIA_UPDATE_CERT) { throw 'Publisher mismatch' }
            }
        """.trimIndent()
        private val VERIFY_SCRIPT = verification + "\ntry { Assert-Update; exit 0 } catch { exit 1 }"
        private val INSTALL_SCRIPT = verification + "\n" + """
            try {
                ${'$'}parent = Get-Process -Id ([int]${'$'}env:LISTAMIA_UPDATE_PID) -ErrorAction SilentlyContinue
                if (${'$'}parent) { Wait-Process -InputObject ${'$'}parent -Timeout 45 -ErrorAction Stop }
                Assert-Update
                Start-Process -FilePath ${'$'}env:LISTAMIA_UPDATE_FILE -ErrorAction Stop
            } catch {
                Add-Type -AssemblyName System.Windows.Forms
                [void][System.Windows.Forms.MessageBox]::Show('Не удалось проверить или запустить обновление. Откройте Листамию и повторите попытку.','Листамия')
                exit 1
            }
        """.trimIndent()
    }
}
