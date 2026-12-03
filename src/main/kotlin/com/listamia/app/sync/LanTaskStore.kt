package com.listamia.app.sync

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class LanTaskSnapshot(val storeId: String, val revision: Long = 0, val title: String = "")

@Serializable
internal data class LanTaskEdit(val storeId: String, val id: String, val base: Long, val title: String)

internal data class LanTaskResult(val task: LanTaskSnapshot, val conflict: Boolean = false)

@Serializable
private data class LanTaskState(val task: LanTaskSnapshot, val applied: Map<String, LanTaskEdit> = emptyMap())

internal class LanTaskStore(private val path: Path) {
    private var state = if (Files.exists(path)) {
        Json.decodeFromString<LanTaskState>(Files.readString(path))
    } else {
        LanTaskState(LanTaskSnapshot(UUID.randomUUID().toString())).also(::persist)
    }

    @Synchronized fun snapshot(): LanTaskSnapshot = state.task

    @Synchronized fun apply(edit: LanTaskEdit): LanTaskResult {
        if (edit.title.isBlank() || edit.title.length > 500 || edit.title != edit.title.trim() ||
            runCatching { UUID.fromString(edit.id).toString() }.getOrNull() != edit.id || edit.base < 0) {
            throw IOException("Неверная тестовая правка")
        }
        val previous = state.applied[edit.id]
        if (previous != null) {
            if (previous != edit) throw IOException("Идентификатор уже использован для другой правки")
            return LanTaskResult(state.task)
        }
        if (edit.storeId != state.task.storeId || edit.base != state.task.revision) {
            return LanTaskResult(state.task, conflict = true)
        }
        val next = LanTaskState(state.task.copy(revision = state.task.revision + 1, title = edit.title),
            state.applied + (edit.id to edit))
        persist(next)
        state = next
        return LanTaskResult(next.task)
    }

    private fun persist(value: LanTaskState) {
        writeLanFile(path, Json.encodeToString(value))
    }
}

internal fun writeLanFile(path: Path, value: String) {
    val directory = path.toAbsolutePath().parent
    Files.createDirectories(directory)
    val scratch = Files.createTempFile(directory, "lan-", ".tmp")
    try {
        FileChannel.open(scratch, WRITE, TRUNCATE_EXISTING).use { channel ->
            val bytes = ByteBuffer.wrap(value.toByteArray())
            while (bytes.hasRemaining()) channel.write(bytes)
            channel.force(true)
        }
        Files.move(scratch, path, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(scratch)
    }
}
