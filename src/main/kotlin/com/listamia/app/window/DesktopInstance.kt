package com.listamia.app.window

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** A per-profile OS lock survives window hiding and is released even on a crash. */
internal class DesktopInstance private constructor(
    private val directory: Path,
    private val channel: FileChannel,
    private val lock: FileLock
) : AutoCloseable {
    suspend fun listen(restore: () -> Unit, closeForUpdate:()->Unit) {
        val request = directory.resolve("show-window.request")
        val shutdown = directory.resolve("close-for-update.request")
        directory.fileSystem.newWatchService().use { watcher ->
            directory.register(watcher, ENTRY_CREATE)
            while (true) {
                // Check after registration, including requests made during startup.
                if (Files.deleteIfExists(shutdown)) closeForUpdate()
                if (Files.deleteIfExists(request)) restore()
                val key = runInterruptible(Dispatchers.IO) { watcher.take() }
                key.pollEvents()
                if (!key.reset()) return
            }
        }
    }

    override fun close() {
        try { lock.release() } finally { channel.close() }
    }

    companion object {
        fun acquireOrShow(directory: Path, showExisting: Boolean = true): DesktopInstance? {
            Files.createDirectories(directory)
            val channel = FileChannel.open(directory.resolve("instance.lock"), CREATE, WRITE)
            try {
                val lock = channel.tryLock()
                if (lock != null) {
                    Files.deleteIfExists(directory.resolve("close-for-update.request"))
                    return DesktopInstance(directory, channel, lock)
                }
                // Concurrent shortcuts may share one pending request.
                try { if (showExisting) Files.createFile(directory.resolve("show-window.request")) }
                catch (_: java.nio.file.FileAlreadyExistsException) { }
                channel.close()
                return null
            } catch (e: Exception) {
                channel.close()
                throw e
            }
        }
    }
}
