package com.listamia.app.data

import com.listamia.app.domain.Recurrence
import com.listamia.app.domain.TaskChecklist
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.HexFormat
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal object PortableDiaryBackup {
    const val TEMPLATES = "portable.android.templates"
    private const val FORMAT = 6
    private const val MAX_METADATA = 32 * 1024 * 1024
    private const val MAX_TOTAL = 2L * 1024 * 1024 * 1024
    private const val MAX_FILES = 50_000
    private val json = Json { encodeDefaults = true }
    private val taskFields = mapOf(
        "dateEpochDay" to "date", "startMinute" to "start", "endMinute" to "end",
        "createdAtEpochMillis" to "created", "updatedAtEpochMillis" to "updated",
        "repeatRule" to "rule", "repeatInterval" to "interval", "repeatDays" to "days",
        "seriesId" to "series", "occurrenceDay" to "occurrence", "repeatUntilDay" to "until",
        "repeatCount" to "count", "reminderOffsets" to "offsets", "reminderMinute" to "reminder",
        "checklistData" to "checklist", "customCategoryId" to "customCategory",
    )
    private val androidFields = taskFields.entries.associate { (local, remote) -> remote to local }
    private val icons = setOf("folder", "calendar", "star", "list", "clock", "notebook", "image", "pen", "chart", "sparkles")

    @Serializable private data class Category(val id: String, val title: String, val color: Int?, val icon: String, val position: Int, val hidden: Boolean)
    @Serializable private data class Note(val date: Long, val content: String, val updated: Long)
    @Serializable private data class FileEntry(val id: String, val owner: String, val name: String, val mime: String, val bytes: Long, val added: Long)
    @Serializable private data class Frame(
        val format: Int, val tasks: List<JsonObject>, val notes: List<Note>, val attachments: List<FileEntry>,
        val categories: List<Category> = emptyList(), val templates: JsonArray = JsonArray(emptyList()),
        val preferences: JsonObject, val source: String? = null,
    )
    @Serializable private data class Manifest(val format: Int, val dataSha256: String, val files: Map<String, String>)

    fun write(destination: Path, database: Connection) {
        val target = destination.toAbsolutePath().normalize()
        require(Files.isDirectory(target.parent) && !Files.exists(target)) { "Выберите новый архив в доступной папке." }
        val temporary = Files.createTempFile(target.parent, ".listamia-portable-", ".partial")
        try {
            database.autoCommit = false
            val tasks = database.query("SELECT payload FROM tasks ORDER BY id") {
                convertTask(Json.parseToJsonElement(it.getString(1)).jsonObject, taskFields)
            }
            val notes = database.query("SELECT day,content,updated FROM daily_notes ORDER BY day") {
                Note(it.getLong(1), it.getString(2), it.getLong(3))
            }
            val categories = database.query("SELECT id,title,color,icon,position,hidden FROM task_categories ORDER BY position,id") {
                Category(it.getString(1), it.getString(2), (it.getObject(3) as? Number)?.toInt(), it.getString(4),
                    it.getInt(5), it.getBoolean(6))
            }
            val attachments = database.query("SELECT id,owner,name,mime,bytes,added FROM attachments ORDER BY id") {
                val owner = it.getString(2)
                FileEntry(it.getString(1), if (owner.startsWith("note:")) "day:" + owner.removePrefix("note:") else owner,
                    it.getString(3), it.getString(4), it.getLong(5), it.getLong(6))
            }
            require(attachments.size <= MAX_FILES && attachments.sumOf { it.bytes } <= MAX_TOTAL)
            val templates = database.query("SELECT value FROM preferences WHERE key='$TEMPLATES'") {
                Json.parseToJsonElement(it.getString(1)).jsonArray
            }.singleOrNull() ?: JsonArray(emptyList())
            val preferences = JsonObject(listOf("listamia_appearance", "listamia_reminders", "listamia_updates")
                .associateWith { JsonObject(emptyMap()) })
            val data = json.encodeToString(Frame(FORMAT, tasks, notes, attachments, categories, templates, preferences, "windows"))
                .encodeToByteArray()
            require(data.size <= MAX_METADATA) { "Дневник слишком большой для совместимого архива." }
            ZipOutputStream(Files.newOutputStream(temporary).buffered()).use { zip ->
                zip.addBytes("data.json", data)
                val digests = mutableMapOf<String, String>()
                database.createStatement().use { query ->
                    query.executeQuery("SELECT id,bytes,data FROM attachments ORDER BY id").use { rows ->
                        while (rows.next()) {
                            val id = rows.getString(1)
                            val bytes = rows.getLong(2)
                            require(uuid(id) && bytes in 0..AttachmentChanges.MAX_FILE)
                            val content = rows.getBytes(3)
                            require(content.size.toLong() == bytes)
                            zip.addBytes("files/$id", content)
                            digests[id] = sha(content)
                        }
                    }
                }
                zip.addBytes("manifest.json", json.encodeToString(Manifest(FORMAT, sha(data), digests)).encodeToByteArray())
            }
            ZipFile(temporary.toFile()).use { readMetadata(it) }
            java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE).use { it.force(true) }
            Files.move(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun open(zip: ZipFile, path: Path): VerifiedDiaryBackup {
        val (frame, manifest) = readMetadata(zip)
        val tasks = frame.tasks.map { json.decodeFromJsonElement<TaskEntity>(convertTask(it, androidFields)) }
        val ids = tasks.associateBy { it.id }
        require(tasks.size == ids.size && tasks.all {
            taskId(it.id) && validDay(it.dateEpochDay) && it.durationDays in 0..366 && validDay(it.endDay()) &&
                it.title.isNotBlank() && it.title.length <= 100_000 && it.description.length <= 4_000_000 &&
                listOf(it.startMinute, it.endMinute, it.reminderMinute).all { time -> time == null || time in 0..1439 } &&
                TaskChecklist.valid(it.checklistData) && it.moveHistory.length <= 1_000_000 &&
                Recurrence.validPattern(it.repeatRule, it.repeatInterval, it.repeatDays) &&
                (it.seriesId == null) == (it.occurrenceDay == null) &&
                (it.seriesId == null || ids[it.seriesId]?.repeatRule?.let { rule -> rule != "NONE" } == true)
        }) { "В архиве есть недопустимые задачи." }
        val categoryIds = frame.categories.map { it.id }.toSet()
        require(categoryIds.size == frame.categories.size && frame.categories.all {
            (it.id in setOf("WORK", "PERSONAL") || uuid(it.id)) && it.title == it.title.trim() &&
                it.title.length in 1..40 && it.title.none(Char::isISOControl) && it.icon in icons &&
                it.position in 0..49 && (it.color == null || (it.color ushr 24) == 255)
        } && frame.categories.map { it.title.lowercase(Locale.ROOT) }.distinct().size == frame.categories.size &&
            tasks.all { it.customCategoryId == null || it.customCategoryId in categoryIds }) {
            "В архиве есть недопустимые категории."
        }
        require(frame.notes.map { it.date }.distinct().size == frame.notes.size &&
            frame.notes.all { validDay(it.date) && it.content.length <= 100_000 }) { "В архиве есть недопустимые заметки." }
        require(frame.attachments.all { it.bytes in 0..AttachmentChanges.MAX_FILE } &&
            frame.attachments.sumOf { it.bytes } <= MAX_TOTAL &&
            frame.attachments.map { it.id }.toSet().let { it.size == frame.attachments.size && it == manifest.files.keys })
        DiaryStore(path)
        DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath()).use { db ->
            db.autoCommit = false
            db.prepareStatement("INSERT INTO tasks(id,day,payload) VALUES(?,?,?)").use { sql ->
                tasks.forEach { task ->
                    sql.setString(1, task.id)
                    sql.setLong(2, task.dateEpochDay)
                    sql.setString(3, json.encodeToString(task))
                    sql.executeUpdate()
                }
            }
            db.prepareStatement("INSERT INTO daily_notes(day,content,updated) VALUES(?,?,?)").use { sql ->
                frame.notes.forEach { note ->
                    sql.setLong(1, note.date)
                    sql.setString(2, note.content)
                    sql.setLong(3, note.updated)
                    sql.executeUpdate()
                }
            }
            db.prepareStatement("INSERT OR REPLACE INTO task_categories(id,title,color,icon,position,hidden) VALUES(?,?,?,?,?,?)").use { sql ->
                frame.categories.forEach { category ->
                    sql.setString(1, category.id)
                    sql.setString(2, category.title)
                    sql.setObject(3, category.color)
                    sql.setString(4, category.icon)
                    sql.setInt(5, category.position)
                    sql.setBoolean(6, category.hidden)
                    sql.executeUpdate()
                }
            }
            db.prepareStatement("INSERT INTO preferences(key,value) VALUES(?,?)").use {
                it.setString(1, TEMPLATES)
                it.setString(2, frame.templates.toString())
                it.executeUpdate()
            }
            db.prepareStatement("INSERT INTO attachments(id,owner,name,mime,bytes,added,data) VALUES(?,?,?,?,?,?,?)").use { sql ->
                frame.attachments.forEach { a ->
                    require(uuid(a.id) && a.name.isNotBlank() && a.name.length <= 200 &&
                        a.name.none { it in "/\\" || it.isISOControl() } &&
                        a.mime.length <= 200 && '/' in a.mime && a.mime.none(Char::isISOControl))
                    val owner = when {
                        a.owner.startsWith("day:") -> "note:" + a.owner.removePrefix("day:").toLong().also { require(validDay(it)) }
                        a.owner.startsWith("task:") && a.owner.removePrefix("task:") in ids -> a.owner
                        else -> error("Недопустимый владелец вложения.")
                    }
                    val file = zip.getEntry("files/${a.id}") ?: error("В архиве отсутствует вложение.")
                    require(file.size == a.bytes)
                    val content = zip.getInputStream(file).use { it.readNBytes(a.bytes.toInt() + 1) }
                    require(content.size.toLong() == a.bytes && sha(content) == manifest.files[a.id]) {
                        "Контрольная сумма вложения не совпадает."
                    }
                    sql.setString(1, a.id)
                    sql.setString(2, owner)
                    sql.setString(3, a.name)
                    sql.setString(4, a.mime)
                    sql.setLong(5, a.bytes)
                    sql.setLong(6, a.added)
                    sql.setBytes(7, content)
                    sql.executeUpdate()
                }
            }
            db.commit()
        }
        return VerifiedDiaryBackup(path, DiaryBackupPreview(tasks.size.toLong(), frame.notes.size.toLong(), frame.attachments.size.toLong()),
            preservePlatformSettings = true)
    }

    private fun readMetadata(zip: ZipFile): Pair<Frame, Manifest> {
        require(zip.size() in 2..MAX_FILES + 2)
        fun entry(name: String): ByteArray {
            val file = zip.getEntry(name) ?: error("В архиве отсутствует $name.")
            require(file.size in 1..MAX_METADATA.toLong())
            return zip.getInputStream(file).use { it.readNBytes(file.size.toInt() + 1) }.also {
                require(it.size.toLong() == file.size)
            }
        }
        val manifest = json.decodeFromString<Manifest>(entry("manifest.json").decodeToString())
        val data = entry("data.json")
        require(manifest.format in 1..FORMAT && manifest.dataSha256 == sha(data)) {
            "Контрольная сумма данных не совпадает."
        }
        val frame = json.decodeFromString<Frame>(data.decodeToString())
        require(frame.format == manifest.format && frame.tasks.size <= 200_000 &&
            frame.notes.size <= 200_000 && frame.categories.size <= 50 && frame.templates.size <= 100)
        val names = zip.entries().toList().map { it.name }
        require(names.toSet().size == names.size &&
            names.toSet() == manifest.files.keys.map { id -> require(uuid(id)); "files/$id" }.toSet() + setOf("data.json", "manifest.json"))
        return frame to manifest
    }

    private fun convertTask(data: JsonObject, names: Map<String, String>) =
        JsonObject(data.entries.associate { (key, value) -> (names[key] ?: key) to value })

    private fun taskId(id: String): Boolean {
        val prefix = id.substringBefore(':')
        return uuid(prefix) && (prefix == id || id.substringAfter(':').toLongOrNull()?.let(::validDay) == true)
    }

    private fun uuid(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    private fun validDay(day: Long) = day in -719162L..2932896L
    private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun ZipOutputStream.addBytes(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    private fun <T> Connection.query(sql: String, read: (ResultSet) -> T): List<T> =
        createStatement().use { statement ->
            statement.executeQuery(sql).use { rows -> buildList { while (rows.next()) add(read(rows)) } }
        }
}
