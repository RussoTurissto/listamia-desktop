package com.listamia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.listamia.app.sync.LanPairingCode
import com.listamia.app.sync.LanPhoneAccess
import com.listamia.app.sync.LanIdentity
import com.listamia.app.sync.LanProbe
import com.listamia.app.sync.LanTaskEdit
import com.listamia.app.sync.LanTaskStore
import com.listamia.app.sync.writeLanFile
import com.listamia.app.data.WindowsTaskSync
import java.nio.file.Path
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.delay

internal class LanProbeState(private val profile: Path, val diary: WindowsTaskSync, val testMode: Boolean) {
    val tasks by lazy { if (testMode) LanTaskStore(profile.resolve("sync-test-task.json")) else null }
    private val phones by lazy { LanPhoneAccess(profile.resolve("paired-phone.sha256")) }
    private val autostart = profile.resolve("server.enabled")
    var session by mutableStateOf<LanProbe?>(null)
        private set
    var message by mutableStateOf("")
        private set

    fun start() {
        if (session != null) return
        val password = (if (testMode) System.getenv("LISTAMIA_LAN_PFX_PASSWORD").orEmpty() else UUID.randomUUID().toString()).toCharArray()
        try {
            val host = System.getenv("LISTAMIA_LAN_HOST")?.takeIf { testMode } ?: LanIdentity.localAddress()
            val certificate = System.getenv("LISTAMIA_LAN_PFX")?.takeIf { testMode }
            val server = if (certificate != null) LanProbe.start(host, Path.of(certificate), password, tasks, phones, diary)
                else LanProbe.start(host, LanIdentity.keyStore(profile, host, password), password, null, phones, diary)
            try {
                if (!testMode) writeLanFile(autostart, "enabled")
                session = server
            } catch (error: Exception) {
                server.close()
                throw error
            }
            message = "ПК готов принять подключение в локальной сети."
        } catch (_: java.net.BindException) {
            message = "Порт ${LanProbe.PORT} занят или недоступен."
        } catch (error: IllegalArgumentException) {
            message = error.message ?: "Проверьте параметры подключения."
        } catch (_: Exception) {
            message = "Не удалось запустить обмен. Проверьте подключение ПК к локальной сети."
        } finally {
            password.fill('\u0000')
        }
    }

    fun stop() {
        try {
            Files.deleteIfExists(autostart)
        } catch (_: java.io.IOException) {
            message = "Не удалось изменить настройку запуска."
            return
        }
        close()
        message = "Обмен остановлен."
    }

    fun close() {
        session?.close()
        session = null
    }

    fun resume() { if (!testMode && Files.exists(autostart)) start() }

    fun removePhone() {
        try {
            session?.removePhone()
            message = "Телефон отключён."
        } catch (_: java.io.IOException) {
            message = "Не удалось отключить телефон."
        }
    }

    fun enableDiary() {
        message = try {
            diary.enable()
            "Обмен задачами и заметками включён."
        } catch (_: Exception) {
            "Не удалось включить обмен дневником."
        }
    }
}

@Composable
internal fun rememberLanProbe(diary: WindowsTaskSync, localProfile: Path, disabled: Boolean): LanProbeState? {
    if (disabled) return null
    val testProfile = System.getenv("LISTAMIA_LAN_PROFILE")?.takeIf(String::isNotBlank)?.let(Path::of)
    val profile = testProfile ?: localProfile.resolve("sync")
    val state = remember(profile, diary) { LanProbeState(profile, diary, testMode = testProfile != null) }
    LaunchedEffect(state) { state.resume() }
    DisposableEffect(state) { onDispose { state.close() } }
    return state
}

@Composable
internal fun LanProbeSettings(state: LanProbeState) {
    val clipboard = LocalClipboardManager.current
    val session = state.session
    if (session == null) {
        OutlinedButton(onClick = state::start) { Text("Запустить обмен") }
    } else {
        var code by remember(session) { mutableStateOf<LanPairingCode?>(null) }
        var paired by remember(session) { mutableStateOf(session.hasPhone()) }
        LaunchedEffect(session) {
            while (true) {
                paired = session.hasPhone()
                if (!session.hasInvitation()) code = null
                delay(500)
            }
        }
        DisposableEffect(session) { onDispose { session.cancelInvitation() } }
        if (paired) Text("Телефон сопряжён")
        OutlinedButton(onClick = { code = session.newPairingCode() }) {
            Text(if (paired) "Сопрячь другой телефон" else "Подключить телефон")
        }
        code?.let { activeCode ->
            PairingQr(activeCode.qr)
            Text("Отсканируйте QR-код в Листамии на Android. Код действует 3 минуты.")
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(activeCode.manual)) }) { Text("Скопировать код") }
            OutlinedButton(onClick = { session.cancelInvitation(); code = null }) { Text("Отменить сопряжение") }
        }
        if (paired) OutlinedButton(onClick = state::removePhone) { Text("Отключить телефон") }
        if (paired) OutlinedButton(onClick = state::enableDiary) { Text("Включить обмен дневником") }
        OutlinedButton(onClick = state::stop) { Text("Остановить обмен") }
        state.tasks?.let { LanTestTask(it) }
    }
    if (state.message.isNotEmpty()) Text(state.message)
}

@Composable
private fun PairingQr(code: String) {
    val matrix = remember(code) { pairingQrMatrix(code) }
    Canvas(Modifier.size(224.dp).semantics { contentDescription = "QR-код сопряжения" }) {
        drawRect(Color.White)
        val cell = (size.minDimension / matrix.width).toInt().toFloat()
        val inset = ((size.minDimension - cell * matrix.width) / 2).toInt().toFloat()
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix.get(x, y)) drawRect(Color.Black, Offset(inset + x * cell, inset + y * cell), Size(cell, cell))
        }
    }
}

internal fun pairingQrMatrix(code: String) = QRCodeWriter().encode(
    code, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.Q),
)

@Composable
private fun LanTestTask(store: LanTaskStore) {
    var task by remember(store) { mutableStateOf(store.snapshot()) }
    var title by remember(store) { mutableStateOf(task.title) }
    var base by remember(store) { mutableStateOf<Long?>(null) }
    var message by remember(store) { mutableStateOf("") }
    LaunchedEffect(store) {
        while (true) {
            task = store.snapshot()
            if (base == null) title = task.title
            delay(1000)
        }
    }
    Text("Тестовая задача · ревизия ${task.revision}")
    OutlinedTextField(title, { value ->
        if (value.length <= 500) {
            if (base == null) base = task.revision
            title = value
        }
    }, label = { Text("Название тестовой задачи") }, singleLine = true)
    OutlinedButton(enabled = base != null && title.isNotBlank(), onClick = {
        try {
            val result = store.apply(LanTaskEdit(task.storeId, UUID.randomUUID().toString(), requireNotNull(base), title.trim()))
            task = result.task
            if (result.conflict) {
                base = task.revision
                message = "Телефон уже изменил задачу. Текущая версия: ${task.title}. Нажмите ещё раз, чтобы применить свою правку."
            } else {
                base = null
                title = task.title
                message = "Правка сохранена."
            }
        } catch (_: java.io.IOException) {
            message = "Не удалось сохранить тестовую задачу."
        }
    }) { Text("Сохранить тестовую задачу") }
    if (message.isNotEmpty()) Text(message)
}
