package com.listamia.app.update

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import com.listamia.app.ui.DiaryDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UpdateControls(blocked: Boolean, onExit: () -> Unit, dialogHeight: Dp, content: @Composable (() -> Unit, Boolean) -> Unit) {
    val updater = remember { WindowsUpdater() }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var offer by remember { mutableStateOf<UpdateOffer?>(null) }
    var ready by remember { mutableStateOf<ReadyUpdate?>(null) }
    var settings by remember { mutableStateOf(false) }
    var showOffer by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Проверка при запуске включена") }
    var updateError by remember { mutableStateOf<String?>(null) }

    fun check(manual: Boolean) {
        if (checking || downloading || installing) return
        checking = true
        status = "Проверяем обновления…"
        scope.launch {
            try {
                val found = updater.check()
                offer = found
                status = if (found == null) "Новых стабильных версий не найдено" else "Доступна версия " + found.version
                if (found != null) {
                    settings = false
                    showOffer = true
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                status = "Не удалось проверить обновления. Попробуйте позже."
                if (manual) updateError = e.message ?: status
            } finally { checking = false }
        }
    }

    LaunchedEffect(Unit) { check(false) }
    content({ settings = true }, !downloading && !installing)

    if (settings && !blocked && updateError == null) DiaryDialog(
        onDismissRequest = { settings = false },
        title = { Text("Обновления") },
        text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Версия " + UpdateVersion.DISPLAY)
            Text("Проверка стабильных релизов при каждом запуске.")
            Text(status)
            if (!updater.signingConfigured) Text("Подпись этой сборки не настроена. Установка обновлений заблокирована.",
                color = MaterialTheme.colorScheme.error)
        } },
        confirmButton = { Button(onClick = { check(true) }, enabled = !checking) {
            Text(if (checking) "Проверяем…" else "Проверить")
        } },
        dismissButton = { TextButton(onClick = { settings = false }) { Text("Закрыть") } }
    )

    val candidate = offer
    if (showOffer && candidate != null && !blocked && updateError == null) {
        val busy = downloading || installing
        fun closeOffer() {
            if (busy) return
            val old = ready
            ready = null
            showOffer = false
            if (old != null) scope.launch(Dispatchers.IO) { updater.discard(old) }
        }
        DiaryDialog(
            onDismissRequest = { closeOffer() },
            title = { Text(if (ready == null) "Доступно обновление" else "Обновление проверено") },
            text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Установлена: " + UpdateVersion.DISPLAY)
                Text("Доступна: " + candidate.version)
                if (candidate.notes.isNotBlank()) {
                    Text(candidate.notes)
                }
                if (downloading) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(if (progress < 1f) "Загрузка: " + (progress * 100).toInt() + "%" else "Проверка SHA-256 и подписи…")
                }
                if (ready != null) Text("Контрольная сумма и подпись подтверждены. Перед установкой ежедневник будет закрыт.")
                if (!updater.signingConfigured) Text("В этой сборке не настроен сертификат. Установка недоступна.",
                    color = MaterialTheme.colorScheme.error)
                if (installing) Text("Подготовка установщика…")
            } },
            confirmButton = { Button(
                enabled = !busy && updater.signingConfigured,
                onClick = {
                    val downloaded = ready
                    if (downloaded == null) {
                        downloading = true
                        progress = 0f
                        scope.launch {
                            try {
                                ready = updater.download(candidate) { value ->
                                    withContext(Dispatchers.Main) { progress = value }
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { updateError = e.message ?: "Не удалось загрузить обновление" }
                            finally { downloading = false }
                        }
                    } else {
                        installing = true
                        scope.launch {
                            try {
                                updater.prepareInstall(downloaded)
                                onExit()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { updateError = e.message ?: "Не удалось запустить установщик" }
                            finally { installing = false }
                        }
                    }
                }) { Text(if (ready == null) "Скачать" else "Установить") } },
            dismissButton = { TextButton(onClick = { closeOffer() }, enabled = !busy) { Text("Позже") } }
        )
    }

    updateError?.let { message ->
        if (!blocked) DiaryDialog(onDismissRequest = { updateError = null },
            title = { Text("Обновление не выполнено") }, text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState())) { Text(message) } },
            confirmButton = { TextButton(onClick = { updateError = null }) { Text("Закрыть") } })
    }
}
