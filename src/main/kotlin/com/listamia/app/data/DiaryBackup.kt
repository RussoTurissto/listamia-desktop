package com.listamia.app.data

import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.DriverManager
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json

internal data class DiaryBackupPreview(val tasks: Long, val notes: Long, val attachments: Long)

internal class VerifiedDiaryBackup(
    val snapshot: Path,
    val preview: DiaryBackupPreview,
    val preservePlatformSettings: Boolean = false,
) : AutoCloseable {
    override fun close() { Files.deleteIfExists(snapshot) }
}

internal object DiaryBackup {
    private const val DATABASE = "windows-diary.db"
    private const val MANIFEST = "manifest.txt"
    private const val SIGNATURE = "Listamia Windows Backup 1"
    private val hashPattern = Regex("[0-9a-f]{64}")
    internal val tables = mapOf(
        "tasks" to "id,day,payload", "daily_notes" to "day,content,updated",
        "preferences" to "key,value", "deleted_tasks" to "id,deleted",
        "attachments" to "id,owner,name,mime,bytes,added,data", "delivered_reminders" to "id,due",
        "task_categories" to "id,title,color,icon,position,hidden",
    )

    fun write(destination: Path, snapshot: (Path) -> Unit) {
        val target = destination.toAbsolutePath().normalize()
        require(Files.isDirectory(target.parent) && !Files.exists(target)) { "Выберите новый файл в доступной папке" }
        val database = Files.createTempFile(target.parent, ".listamia-", ".db")
        val archive = try { Files.createTempFile(target.parent, ".listamia-", ".partial") }
            catch (error: Exception) { Files.deleteIfExists(database); throw error }
        try {
            snapshot(database)
            val size = Files.size(database)
            ZipOutputStream(Files.newOutputStream(archive).buffered()).use { output ->
                output.putNextEntry(ZipEntry(DATABASE))
                val hash = Files.newInputStream(database).use { copy(it, output, size) }
                output.closeEntry()
                output.putNextEntry(ZipEntry(MANIFEST))
                output.write("$SIGNATURE\n$size\n$hash\n".toByteArray())
                output.closeEntry()
            }
            open(archive, target.parent).use { }
            java.nio.channels.FileChannel.open(archive, java.nio.file.StandardOpenOption.WRITE).use { it.force(true) }
            Files.move(archive, target)
        } finally {
            Files.deleteIfExists(database)
            Files.deleteIfExists(archive)
        }
    }

    fun open(archive: Path, temporaryDirectory: Path? = null): VerifiedDiaryBackup {
        val scratch = if (temporaryDirectory == null) Files.createTempFile("listamia-restore-", ".db")
            else Files.createTempFile(temporaryDirectory, ".listamia-verify-", ".db")
        try {
            ZipFile(archive.toFile()).use { input ->
                if (input.getEntry("data.json") != null) return PortableDiaryBackup.open(input, scratch)
                require(input.size() == 2 && input.getEntry(DATABASE) != null && input.getEntry(MANIFEST) != null) {
                    "Это не резервная копия Листамии Windows"
                }
                val manifestBytes = input.getInputStream(input.getEntry(MANIFEST)).use { it.readNBytes(257) }
                require(manifestBytes.size <= 256) { "Некорректное описание резервной копии" }
                val fields = manifestBytes.decodeToString().trimEnd().split('\n')
                require(fields.size == 3 && fields[0] == SIGNATURE && hashPattern.matches(fields[2])) {
                    "Формат резервной копии не поддерживается"
                }
                val size = fields[1].toLongOrNull() ?: error("Некорректный размер базы")
                require(size > 0 && size == input.getEntry(DATABASE).size) { "Размер базы не совпадает с описанием" }
                require(Files.getFileStore(scratch).usableSpace >= size) { "Недостаточно места для проверки копии" }
                val hash = input.getInputStream(input.getEntry(DATABASE)).use { source ->
                    Files.newOutputStream(scratch).use { copy(source, it, size) }
                }
                require(hash == fields[2]) { "Контрольная сумма базы не совпадает" }
            }
            return VerifiedDiaryBackup(scratch, inspect(scratch))
        } catch (error: Exception) {
            Files.deleteIfExists(scratch)
            throw error
        }
    }

    private fun inspect(path: Path): DiaryBackupPreview =
        DriverManager.getConnection("jdbc:sqlite:${path.toUri().toASCIIString()}?mode=ro").use { database ->
            database.createStatement().use { statement ->
                statement.execute("PRAGMA trusted_schema=OFF")
                statement.executeQuery("PRAGMA quick_check").use { rows ->
                    require(rows.next() && rows.getString(1) == "ok" && !rows.next()) { "База резервной копии повреждена" }
                }
                statement.executeQuery("PRAGMA user_version").use { rows ->
                    require(rows.next() && rows.getInt(1) in 3..7) { "Версия базы в копии не поддерживается" }
                }
                for ((table, columns) in tables) {
                    statement.executeQuery("SELECT type FROM sqlite_master WHERE name='$table'").use { rows ->
                        require(rows.next() && rows.getString(1) == "table") { "В копии отсутствует таблица $table" }
                    }
                    statement.executeQuery("SELECT $columns FROM $table LIMIT 0").close()
                }
                statement.executeQuery("SELECT id,day,payload FROM tasks").use { rows ->
                    while (rows.next()) {
                        val task = Json.decodeFromString<TaskEntity>(rows.getString(3))
                        require(task.id == rows.getString(1) && task.dateEpochDay == rows.getLong(2)) { "Повреждена запись задачи" }
                    }
                }
                statement.executeQuery("SELECT 1 FROM attachments WHERE bytes!=length(data) OR bytes<0 OR bytes>${AttachmentChanges.MAX_FILE} LIMIT 1").use {
                    require(!it.next()) { "В копии есть повреждённое вложение" }
                }
                fun count(table: String): Long = statement.executeQuery("SELECT count(*) FROM $table").use {
                    check(it.next())
                    it.getLong(1)
                }
                DiaryBackupPreview(count("tasks"), count("daily_notes"), count("attachments"))
            }
        }

    private fun copy(input: InputStream, output: OutputStream, expected: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var written = 0L
        while (true) {
            val length = input.read(buffer)
            if (length < 0) break
            require(length <= expected - written) { "В архиве превышен размер базы" }
            output.write(buffer, 0, length)
            digest.update(buffer, 0, length)
            written += length
        }
        require(written == expected) { "Файл базы прочитан не полностью" }
        return HexFormat.of().formatHex(digest.digest())
    }
}
