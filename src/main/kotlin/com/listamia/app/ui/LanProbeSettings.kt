package com.listamia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.drawscope.Stroke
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
    fun hasPairedPhone(): Boolean = runCatching { phones.hasPhone() }.getOrDefault(false)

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
internal fun LanProbeSettings(state: LanProbeState, onBack: () -> Unit = {}) {
    val clipboard = LocalClipboardManager.current
    val session = state.session
    var confirmStop by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var code by remember(session) { mutableStateOf<LanPairingCode?>(null) }
    var paired by remember(session) { mutableStateOf(state.hasPairedPhone()) }
    var contact by remember(session) { mutableStateOf(session?.lastContactMillis() ?: 0L) }
    var exchange by remember(session) { mutableStateOf(session?.lastExchangeMillis() ?: 0L) }
    var now by remember(session) { mutableStateOf(System.currentTimeMillis()) }
    var diaryEnabled by remember { mutableStateOf(runCatching { state.diary.isEnabled() }.getOrDefault(false)) }
    LaunchedEffect(session) {
        while (true) {
            paired = state.hasPairedPhone()
            contact = session?.lastContactMillis() ?: 0L
            exchange = session?.lastExchangeMillis() ?: 0L
            now = System.currentTimeMillis()
            if (session?.hasInvitation() != true) code = null
            delay(500)
        }
    }
    DisposableEffect(session) { onDispose { session?.cancelInvitation() } }
    val online = session != null && paired && contact > 0 && now - contact in 0..20000
    LanStatusCard(
        title = when {
            online -> "Телефон на связи"
            paired -> "Телефон сопряжён"
            else -> "Телефон не подключён"
        },
        detail = when {
            session == null -> "Обмен данными остановлен"
            online -> "Обмен по локальной сети включён"
            paired -> "Ожидание связи с телефоном"
            else -> "ПК готов к сопряжению"
        },
        caption = if (exchange > 0) "Последний запрос обмена: " +
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(java.util.Date(exchange))
        else "Все изменения сохраняются локально",
        online = online
    )
    SyncMenuAction(if (session == null) "Запустить обмен" else "Остановить обмен",
        "refresh", filled = session == null, chevron = false) {
        if (session == null) state.start() else confirmStop = true
    }
    SyncMenuAction(if (paired) "Сопрячь другой телефон" else "Подключить телефон",
        "qr", enabled = session != null) { code = session?.newPairingCode() }
    SyncMenuAction("Состояние обмена", "list") { showDetails = true }
    SyncMenuAction("Настройки синхронизации", "settings") { showSettings = true }
    if (state.message.isNotEmpty()) Text(state.message, style = MaterialTheme.typography.bodySmall)
    state.tasks?.let { LanTestTask(it) }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SyncMenuAction("Отключить телефон", "close", enabled = paired && session != null,
            modifier = Modifier.weight(1f), chevron = false) { confirmRemove = true }
        SyncMenuAction("Назад", "back", modifier = Modifier.weight(1f), chevron = false, action = onBack)
    }

    code?.let { activeCode ->
        val dismiss = { session?.cancelInvitation(); code = null; Unit }
        DiaryDialog(onDismissRequest = dismiss, title = { Text("Сопряжение с Android") },
            text = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { PairingQr(activeCode.qr) }
                Text("Отсканируйте QR-код в Листамии на Android. Код действует 3 минуты.")
                SyncMenuAction("Скопировать код", "list", chevron = false) { clipboard.setText(AnnotatedString(activeCode.manual)) }
            }, confirmButton = { TextButton(onClick = dismiss) { Text("Закрыть") } })
    }
    if (showDetails) DiaryDialog(onDismissRequest = { showDetails = false },
        title = { Text("Состояние обмена") }, text = {
            Text(if (session != null) "Обмен запущен" else "Обмен остановлен")
            Text(if (paired) "Телефон сопряжён" else "Телефон не подключён")
            Text(if (diaryEnabled) "Обмен дневником включён" else "Обмен дневником не включён")
            if (contact > 0) Text("Последняя связь: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(contact)))
            if (exchange > 0) Text("Последний запрос обмена: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(exchange)))
            Text("Для немедленного обмена нажмите «Синхронизировать» на Android.")
        }, confirmButton = { TextButton(onClick = { showDetails = false }) { Text("Закрыть") } })
    if (showSettings) DiaryDialog(onDismissRequest = { showSettings = false },
        title = { Text("Настройки синхронизации") }, text = {
            Text("При включённом обмене сервер запускается вместе с Листамией.")
            Text(if (diaryEnabled) "Обмен дневником включён" else "Обмен дневником не включён")
            SyncMenuAction("Включить обмен дневником", "list",
                enabled = session != null && paired && !diaryEnabled, chevron = false) {
                state.enableDiary()
                diaryEnabled = runCatching { state.diary.isEnabled() }.getOrDefault(false)
            }
            if (state.message.isNotEmpty()) Text(state.message, style = MaterialTheme.typography.bodySmall)
        }, confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Закрыть") } })
    if (confirmRemove) DiaryDialog(onDismissRequest = { confirmRemove = false },
        title = { Text("Отключить телефон?") }, text = { Text("Данные дневника останутся на компьютере.") },
        confirmButton = { TextButton(onClick = { confirmRemove = false; state.removePhone() }) { Text("Отключить") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Отмена") } })
    if (confirmStop) DiaryDialog(onDismissRequest = { confirmStop = false },
        title = { Text("Остановить обмен?") }, text = { Text("Изменения будут сохранены локально.") },
        confirmButton = { TextButton(onClick = { confirmStop = false; state.stop() }) { Text("Остановить") } },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Отмена") } })
}

@Composable
internal fun LanStatusCard(title: String, detail: String, caption: String, online: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().testTag("lan-status"), shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceVariant.copy(alpha = .50f), border = BorderStroke(1.dp, scheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SyncGlyph(if (online) "phone-online" else "phone", Modifier.size(42.dp), scheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodyMedium)
                Text(caption, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun SyncMenuAction(label: String, kind: String, enabled: Boolean = true,
    modifier: Modifier = Modifier, filled: Boolean = false, chevron: Boolean = true, action: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (!enabled) scheme.onSurface.copy(alpha = .38f) else if (filled) scheme.onPrimary else scheme.primary
    val bounds = modifier.fillMaxWidth().heightIn(min = 40.dp)
    val shape = RoundedCornerShape(10.dp)
    val padding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
    val body: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SyncGlyph(kind, Modifier.size(18.dp), tint)
            Text(label, modifier = Modifier.weight(1f), color = tint,
                style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Start)
            if (chevron) SyncGlyph("chevron", Modifier.size(14.dp), tint)
        }
    }
    if (filled) Button(onClick = action, enabled = enabled, modifier = bounds, shape = shape, contentPadding = padding) { body() }
    else OutlinedButton(onClick = action, enabled = enabled, modifier = bounds, shape = shape,
        contentPadding = padding, border = BorderStroke(1.dp, if (enabled) scheme.outline else scheme.outlineVariant)) { body() }
}

@Composable
private fun SyncGlyph(kind: String, modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()
        fun line(x: Float, y: Float, a: Float, b: Float) = drawLine(tint, Offset(w*x,h*y), Offset(w*a,h*b), stroke)
        when (kind) {
            "phone", "phone-online" -> {
                drawRoundRect(tint, Offset(w*.22f,h*.05f), Size(w*.56f,h*.90f),
                    cornerRadius=androidx.compose.ui.geometry.CornerRadius(w*.08f),style=Stroke(stroke))
                line(.40f,.15f,.60f,.15f); line(.42f,.83f,.58f,.83f)
                if (kind == "phone-online") { line(.34f,.49f,.46f,.61f);line(.46f,.61f,.66f,.38f) }
                else { line(.38f,.41f,.62f,.65f);line(.38f,.65f,.62f,.41f) }
            }
            "qr" -> {
                for ((x,y) in listOf(.1f to .1f,.6f to .1f,.1f to .6f)) {
                    drawRect(tint, Offset(w*x,h*y), Size(w*.3f,h*.3f), style=Stroke(stroke))
                }
                line(.6f,.6f,.9f,.6f); line(.9f,.6f,.9f,.9f); line(.6f,.9f,.8f,.9f)
            }
            "refresh" -> {
                drawArc(tint, 35f, 290f, false, Offset(w*.13f,h*.13f), Size(w*.74f,h*.74f), style=Stroke(stroke))
                line(.85f,.1f,.85f,.42f); line(.55f,.42f,.85f,.42f)
            }
            "close" -> { line(.2f,.2f,.8f,.8f); line(.8f,.2f,.2f,.8f) }
            "chevron" -> { line(.35f,.2f,.65f,.5f);line(.65f,.5f,.35f,.8f) }
            "back" -> { line(.8f,.5f,.2f,.5f);line(.2f,.5f,.48f,.22f);line(.2f,.5f,.48f,.78f) }
            "settings" -> {
                drawCircle(tint,w*.29f,style=Stroke(stroke));drawCircle(tint,w*.11f,style=Stroke(stroke))
                for (i in 0 until 8) {
                    val a=i*Math.PI/4
                    line((.5+.29*kotlin.math.cos(a)).toFloat(),(.5+.29*kotlin.math.sin(a)).toFloat(),
                        (.5+.43*kotlin.math.cos(a)).toFloat(),(.5+.43*kotlin.math.sin(a)).toFloat())
                }
            }
            else -> for (y in listOf(.22f,.5f,.78f)) {
                drawCircle(tint,w*.04f,Offset(w*.14f,h*y)); line(.3f,y,.9f,y)
            }
        }
    }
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
