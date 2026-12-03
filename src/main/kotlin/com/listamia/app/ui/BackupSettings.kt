package com.listamia.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.listamia.app.data.DiaryBackup
import com.listamia.app.data.DiaryStore
import com.listamia.app.data.VerifiedDiaryBackup
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.swing.JFileChooser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FOLDER = "backup.folder"
private const val HOURS = "backup.hours"
private const val LAST = "backup.last"
private const val STATUS = "backup.status"

private fun backupName(): String = "Listamia-Windows-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}-${UUID.randomUUID().toString().take(8)}.zip"

@Composable
internal fun RunningBackups(store: DiaryStore) {
    LaunchedEffect(store) {
        while (true) {
            val succeeded = withContext(Dispatchers.IO) {
                try {
                    val hours = store.preference(HOURS)?.toIntOrNull()?.takeIf { it == 24 || it == 168 }
                    val folder = store.preference(FOLDER)
                    val last = store.preference(LAST)?.toLongOrNull() ?: 0L
                    val now = System.currentTimeMillis()
                    if (hours != null && !folder.isNullOrBlank() && (now < last || now - last >= hours * 3_600_000L)) {
                        store.writeBackup(Path.of(folder).resolve(backupName()))
                        store.setPreferences(mapOf(LAST to now.toString(), STATUS to "Автоматическая копия сохранена"))
                    }
                    true
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    runCatching { store.setPreference(STATUS, "Автоматическая копия не создана. Проверьте папку хранения.") }
                    false
                }
            }
            delay(if (succeeded) 60_000L else 600_000L)
        }
    }
}

@Composable
internal fun DiaryBackupDialog(store: DiaryStore, onClose: () -> Unit, onRestoring: (Boolean) -> Unit, onRestored: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<VerifiedDiaryBackup?>(null) }
    var currentFile by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf(store.preference(FOLDER).orEmpty()) }
    var hours by remember { mutableStateOf(store.preference(HOURS)?.toIntOrNull() ?: 0) }
    var status by remember { mutableStateOf(store.preference(STATUS).orEmpty()) }
    var busy by remember { mutableStateOf(false) }

    DisposableEffect(pending) {
        val verified = pending
        onDispose { runCatching { verified?.close() } }
    }

    fun execute(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                status = error.message ?: "Операция с резервной копией не выполнена"
            } finally {
                busy = false
            }
        }
    }

    fun close() {
        if (busy) return
        if (pending == null) onClose() else pending = null
    }

    val verified = pending
    DiaryDialog(onDismissRequest = ::close, title = { Text("Резервные копии") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (verified == null) {
                OutlinedButton(enabled = !busy, onClick = {
                    chooseBackupFile(save = true)?.let { target ->
                        execute {
                            withContext(Dispatchers.IO) { store.writeBackup(target) }
                            status = "Копия сохранена: ${target.fileName}"
                        }
                    }
                }) { Text("Создать резервную копию") }
                OutlinedButton(enabled = !busy, onClick = {
                    chooseBackupFile(save = true, portable = true)?.let { target ->
                        execute {
                            withContext(Dispatchers.IO) { store.writePortableBackup(target) }
                            status = "Совместимая копия сохранена: ${target.fileName}"
                        }
                    }
                }) { Text("Создать копию для Android") }
                OutlinedButton(enabled = !busy, onClick = {
                    chooseBackupFile(save = false)?.let { source ->
                        execute {
                            currentFile = source.fileName.toString()
                            pending = withContext(Dispatchers.IO) { DiaryBackup.open(source) }
                            status = ""
                        }
                    }
                }) { Text("Открыть копию для восстановления") }
                Text("Автоматическое копирование")
                OutlinedButton(enabled = !busy, onClick = {
                    val chooser = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
                    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                        val selected = chooser.selectedFile.toPath()
                        execute {
                            withContext(Dispatchers.IO) {
                                require(Files.isDirectory(selected)) { "Выберите доступную папку" }
                                store.setPreference(FOLDER, selected.toAbsolutePath().toString())
                            }
                            folder = selected.toAbsolutePath().toString()
                        }
                    }
                }) { Text("Выбрать папку") }
                if (folder.isNotEmpty()) Text(folder)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((period, name) in listOf(0 to "Выкл.", 24 to "Ежедневно", 168 to "Еженедельно")) {
                        TextButton(enabled = !busy && (period == 0 || folder.isNotEmpty()), onClick = {
                            execute {
                                withContext(Dispatchers.IO) { store.setPreference(HOURS, period.toString()) }
                                hours = period
                                status = "Расписание сохранено"
                            }
                        }) { Text(if (hours == period) "✓ $name" else name) }
                    }
                }
            } else {
                Text(currentFile)
                Text("Задач: ${verified.preview.tasks} · заметок: ${verified.preview.notes} · вложений: ${verified.preview.attachments}")
                Text("Данные дневника будут заменены. Перед восстановлением будет создана страховочная копия.")
            }
            if (busy) Text("Выполняется операция…")
            if (status.isNotEmpty()) Text(status)
        }
    }, confirmButton = {
        if (verified == null) TextButton(enabled = !busy, onClick = ::close) { Text("Закрыть") }
        else TextButton(enabled = !busy, onClick = {
            execute {
                onRestoring(true)
                try {
                    val safety = withContext(Dispatchers.IO) { store.restoreBackup(verified) }
                    pending = null
                    status = "Дневник восстановлен. Страховочная копия: ${safety.fileName}"
                    onRestored()
                } finally {
                    onRestoring(false)
                }
            }
        }) { Text("Восстановить дневник") }
    }, dismissButton = {
        if (verified != null) TextButton(enabled = !busy, onClick = ::close) { Text("Отмена") }
    })
}

private fun chooseBackupFile(save: Boolean, portable: Boolean = false): Path? {
    val dialog = FileDialog(null as Frame?, if (save) "Сохранить резервную копию" else "Открыть резервную копию",
        if (save) FileDialog.SAVE else FileDialog.LOAD)
    return try {
        if (save) dialog.file = if (portable) backupName().replace("Windows", "Portable") else backupName()
        dialog.isVisible = true
        dialog.files.singleOrNull()?.toPath()
    } finally {
        dialog.dispose()
    }
}
