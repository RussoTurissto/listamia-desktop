package com.listamia.app.data

import com.listamia.app.domain.TaskChecklist
import java.io.IOException
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

@Serializable internal data class TaskSyncChange(val id: String, val revision: Long, val task: TaskEntity?, val blocked: Boolean = false)
@Serializable internal data class TaskSyncEdit(val operation: String, val id: String, val base: Long, val task: TaskEntity?)
@Serializable internal data class TaskSyncResponse(
    val epoch: String, val changes: List<TaskSyncChange> = emptyList(), val revision: Long? = null,
    val conflict: TaskSyncChange? = null,
)

internal class WindowsTaskSync(private val path: Path) {
    private val remoteWrites = MutableStateFlow(0L)
    val updates = remoteWrites.asStateFlow()
    @Volatile var editingNoteDay: Long? = null

    fun isEnabled(): Boolean = connect().use { epoch(it) != null }

    fun enable(): String = transaction { database ->
        epoch(database)?.let { return@transaction it }
        val epoch = UUID.randomUUID().toString()
        database.prepareStatement("INSERT INTO preferences(key,value) VALUES ('sync.task.epoch',?)").use {
            it.setString(1, epoch)
            it.executeUpdate()
        }
        database.createStatement().use {
            it.executeUpdate("DELETE FROM sync_task_changes")
            it.executeUpdate("INSERT INTO sync_task_changes(taskId,deleted) SELECT id,0 FROM tasks ORDER BY id")
            it.executeUpdate("INSERT INTO sync_task_changes(taskId,deleted) SELECT id,1 FROM deleted_tasks WHERE id NOT IN (SELECT id FROM tasks) ORDER BY id")
            it.executeUpdate("INSERT OR REPLACE INTO sync_note_changes(day) SELECT day FROM daily_notes ORDER BY day")
            it.executeUpdate("INSERT OR REPLACE INTO sync_journal_state VALUES (1,1)")
        }
        epoch
    }

    fun pull(after: Long): TaskSyncResponse = connect().use { database ->
        database.autoCommit = false
        val current = epoch(database) ?: return@use TaskSyncResponse("")
        val ids = database.prepareStatement("SELECT taskId FROM sync_task_changes WHERE sequence>? ORDER BY sequence LIMIT 12").use {
            it.setLong(1, after)
            it.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
        }
        TaskSyncResponse(current, ids.map { change(database, it) })
    }

    fun lookup(id: String): TaskSyncResponse = connect().use { database ->
        require(id.length in 1..100)
        database.autoCommit = false
        val current = epoch(database) ?: return@use TaskSyncResponse("")
        TaskSyncResponse(current, changes = listOf(change(database, id)))
    }

    fun push(expectedEpoch: String, edit: TaskSyncEdit): TaskSyncResponse {
        val result = apply(expectedEpoch, edit)
        if (result.revision != null) remoteWrites.update { it + 1 }
        return result
    }

    fun pullCatalog(): CatalogReply = connect().use { database ->
        database.autoCommit = false
        val epoch = epoch(database) ?: return@use CatalogReply("", emptyList())
        CatalogReply(epoch, catalog(database))
    }

    fun listAttachments(expectedEpoch: String, after: String): AttachmentPage = connect().use { database ->
        require(after.isEmpty() || validAttachmentId(after))
        database.autoCommit = false
        val epoch = epoch(database).orEmpty()
        if (epoch.isEmpty() || epoch != expectedEpoch) return@use AttachmentPage(epoch, emptyList())
        val entries = database.prepareStatement("""SELECT id,owner,name,mime,bytes,added FROM attachments
            WHERE id>? ORDER BY id LIMIT 32""").use {
            it.setString(1, after)
            it.executeQuery().use { rows -> buildList { while (rows.next()) add(sharedAttachment(rows)) } }
        }
        // Keep the original cursor position even when a historical file cannot be exchanged.
        AttachmentPage(epoch, entries)
    }

    fun readAttachment(expectedEpoch: String, id: String): Pair<AttachmentPacket, ByteArray>? = connect().use { database ->
        require(validAttachmentId(id))
        database.autoCommit = false
        if (epoch(database) != expectedEpoch) return@use null
        database.prepareStatement("SELECT id,owner,name,mime,bytes,added,data FROM attachments WHERE id=?").use {
            it.setString(1, id)
            it.executeQuery().use { rows ->
                if (!rows.next()) return@use null
                val metadata = sharedAttachment(rows)
                if (!validSharedAttachment(metadata)) return@use null
                val data = rows.getBytes(7)
                if (metadata.bytes != data.size.toLong()) return@use null
                AttachmentPacket(metadata, attachmentHash(data)) to data
            }
        }
    }

    fun writeAttachment(expectedEpoch: String, packet: AttachmentPacket, data: ByteArray): AttachmentReceipt {
        val file = packet.metadata
        require(validSharedAttachment(file) && data.size.toLong() == file.bytes && attachmentHash(data) == packet.sha256)
        val reply = transaction { database ->
            if (epoch(database) != expectedEpoch) return@transaction AttachmentReceipt("profile")
            if (hasRow(database, "SELECT 1 FROM sync_attachment_retired WHERE id=?", file.id)) {
                return@transaction AttachmentReceipt("retired")
            }
            val stored = database.prepareStatement("SELECT id,owner,name,mime,bytes,added,data FROM attachments WHERE id=?").use {
                it.setString(1, file.id)
                it.executeQuery().use { rows ->
                    if (!rows.next()) null else {
                        val existing = sharedAttachment(rows)
                        val same = existing.owner == file.owner && existing.bytes == file.bytes &&
                            attachmentHash(rows.getBytes(7)) == packet.sha256
                        AttachmentReceipt(if (same) "known" else "conflict")
                    }
                }
            }
            if (stored != null) return@transaction stored
            if (file.owner.startsWith("task:") &&
                !hasRow(database, "SELECT 1 FROM tasks WHERE id=?", file.owner.removePrefix("task:"))) {
                return@transaction AttachmentReceipt("owner")
            }
            val owner = if (file.owner.startsWith("day:")) "note:" + file.owner.removePrefix("day:") else file.owner
            database.prepareStatement("INSERT INTO attachments(id,owner,name,mime,bytes,added,data) VALUES(?,?,?,?,?,?,?)").use {
                it.setString(1, file.id)
                it.setString(2, owner)
                it.setString(3, file.name)
                it.setString(4, file.mime)
                it.setLong(5, file.bytes)
                it.setLong(6, file.addedAt)
                it.setBytes(7, data)
                it.executeUpdate()
            }
            AttachmentReceipt("stored")
        }
        if (reply.status == "stored") remoteWrites.update { it + 1 }
        return reply
    }

    fun renameAttachment(expectedEpoch: String, change: AttachmentRename): AttachmentReceipt {
        require(validAttachmentId(change.id) && validAttachmentName(change.expected) && validAttachmentName(change.next))
        val result = transaction { database ->
            if (epoch(database) != expectedEpoch) return@transaction AttachmentReceipt("profile")
            val name = database.prepareStatement("SELECT name FROM attachments WHERE id=?").use {
                it.setString(1, change.id)
                it.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
            } ?: return@transaction AttachmentReceipt("missing")
            if (name == change.next) return@transaction AttachmentReceipt("known")
            if (name != change.expected) return@transaction AttachmentReceipt("conflict")
            database.prepareStatement("UPDATE attachments SET name=? WHERE id=?").use {
                it.setString(1, change.next)
                it.setString(2, change.id)
                check(it.executeUpdate() == 1)
            }
            AttachmentReceipt("renamed")
        }
        if (result.status == "renamed") remoteWrites.update { it + 1 }
        return result
    }

    fun attachmentDeletions(expectedEpoch: String, ids: List<String>): AttachmentDeletions = connect().use { database ->
        require(ids.size in 1..32 && ids.distinct().size == ids.size && ids.all(::validAttachmentId))
        database.autoCommit = false
        val epoch = epoch(database).orEmpty()
        if (epoch.isEmpty() || epoch != expectedEpoch) return@use AttachmentDeletions(epoch, emptyList())
        val retired = ids.filter { id -> hasRow(database, "SELECT 1 FROM sync_attachment_retired WHERE id=?", id) }
        AttachmentDeletions(epoch, retired)
    }

    fun deleteReviewedAttachment(expectedEpoch: String, reviewed: SharedAttachment): AttachmentReceipt {
        require(validSharedAttachment(reviewed))
        val result = transaction { database ->
            if (epoch(database) != expectedEpoch) return@transaction AttachmentReceipt("profile")
            val current = database.prepareStatement("SELECT id,owner,name,mime,bytes,added FROM attachments WHERE id=?").use {
                it.setString(1, reviewed.id)
                it.executeQuery().use { rows -> if (rows.next()) sharedAttachment(rows) else null }
            }
            if (current == null) {
                val retired = hasRow(database, "SELECT 1 FROM sync_attachment_retired WHERE id=?", reviewed.id)
                return@transaction AttachmentReceipt(if (retired) "deleted" else "missing")
            }
            if (current != reviewed) return@transaction AttachmentReceipt("conflict")
            database.prepareStatement("DELETE FROM attachments WHERE id=?").use {
                it.setString(1, reviewed.id)
                check(it.executeUpdate() == 1)
            }
            AttachmentReceipt("deleted")
        }
        if (result.status == "deleted") remoteWrites.update { it + 1 }
        return result
    }

    private fun sharedAttachment(row: ResultSet): SharedAttachment {
        val localOwner = row.getString(2)
        val owner = if (localOwner.startsWith("note:")) "day:" + localOwner.removePrefix("note:") else localOwner
        return SharedAttachment(row.getString(1), owner, row.getString(3), row.getString(4), row.getLong(5), row.getLong(6))
    }

    private fun attachmentHash(data: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))

    private fun hasRow(database: Connection, query: String, id: String): Boolean =
        database.prepareStatement(query).use {
            it.setString(1, id)
            it.executeQuery().use { rows -> rows.next() }
        }

    fun pushCatalog(edit: CatalogEdit): CatalogReply {
        val reply = transaction { database ->
            val epoch = epoch(database) ?: return@transaction CatalogReply("", emptyList())
            val current = catalog(database)
            if (epoch != edit.epoch || current != edit.expected) return@transaction CatalogReply(epoch, current)
            val next = canonicalCatalog(edit.categories)
            if (!validCatalog(next) || !next.map { it.id }.containsAll(current.map { it.id })) {
                return@transaction CatalogReply(epoch, current)
            }
            database.prepareStatement("""INSERT INTO task_categories(id,title,color,icon,position,hidden) VALUES(?,?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET title=excluded.title,color=excluded.color,icon=excluded.icon,
                position=excluded.position,hidden=excluded.hidden""").use { sql ->
                for (category in next) {
                    sql.setString(1, category.id)
                    sql.setString(2, category.title)
                    sql.setObject(3, category.color)
                    sql.setString(4, category.icon)
                    sql.setInt(5, category.position)
                    sql.setBoolean(6, category.hidden)
                    sql.executeUpdate()
                }
            }
            CatalogReply(epoch, next, accepted = true)
        }
        if (reply.accepted) remoteWrites.update { it + 1 }
        return reply
    }

    private fun catalog(database: Connection): List<CatalogCategory> = database.createStatement().use { sql ->
        sql.executeQuery("SELECT id,title,color,icon,position,hidden FROM task_categories ORDER BY id").use { rows ->
            canonicalCatalog(buildList {
                while (rows.next()) add(CatalogCategory(rows.getString(1), rows.getString(2),
                    (rows.getObject(3) as? Number)?.toInt(), rows.getString(4), rows.getInt(5), rows.getBoolean(6)))
            })
        }
    }

    fun pullNotes(after: Long): NoteReply = connect().use { database ->
        require(after >= 0)
        database.autoCommit = false
        val current = epoch(database) ?: return@use NoteReply("")
        val days = database.prepareStatement("SELECT day FROM sync_note_changes WHERE sequence>? ORDER BY sequence LIMIT 12").use {
            it.setLong(1, after)
            it.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.getLong(1)) } }
        }
        NoteReply(current, changes = days.map { noteChange(database, it) })
    }

    fun lookupNote(day: Long): NoteReply = connect().use { database ->
        database.autoCommit = false
        val current = epoch(database) ?: return@use NoteReply("")
        NoteReply(current, changes = listOf(noteChange(database, day)))
    }

    fun pushNote(expectedEpoch: String, edit: NoteEdit): NoteReply {
        val reply = transaction { database ->
            val current = epoch(database) ?: return@transaction NoteReply("")
            if (current != expectedEpoch) return@transaction NoteReply(current)
            require(edit.base >= 0 && edit.day in -719162L..2932896L)
            require(edit.content == null || (edit.content.isNotEmpty() && edit.content.length <= 100_000))
            val before = noteChange(database, edit.day)
            // A retry after a lost reply observes the same value and needs no new revision.
            if (before.content == edit.content) return@transaction NoteReply(current, accepted = before)
            if (before.revision != edit.base || (edit.content == null && before.hasAttachments)) {
                return@transaction NoteReply(current, conflict = before)
            }
            if (editingNoteDay == edit.day) return@transaction NoteReply(current, busy = true)
            if (edit.content == null) {
                database.prepareStatement("DELETE FROM daily_notes WHERE day=?").use {
                    it.setLong(1, edit.day)
                    it.executeUpdate()
                }
            } else {
                database.prepareStatement("""INSERT INTO daily_notes(day,content,updated) VALUES(?,?,?)
                    ON CONFLICT(day) DO UPDATE SET content=excluded.content,updated=excluded.updated""").use {
                    it.setLong(1, edit.day)
                    it.setString(2, edit.content)
                    it.setLong(3, System.currentTimeMillis())
                    it.executeUpdate()
                }
            }
            NoteReply(current, accepted = noteChange(database, edit.day))
        }
        if (reply.accepted != null) remoteWrites.update { it + 1 }
        return reply
    }

    private fun noteChange(database: Connection, day: Long): NoteChange = database.prepareStatement("""
        SELECT j.sequence,n.content,EXISTS(SELECT 1 FROM attachments WHERE owner='note:'||?)
        FROM (SELECT ? AS day) d LEFT JOIN sync_note_changes j ON d.day=j.day LEFT JOIN daily_notes n ON d.day=n.day
    """).use {
        it.setLong(1, day)
        it.setLong(2, day)
        it.executeQuery().use { rows ->
            check(rows.next())
            NoteChange(day, rows.getLong(1), rows.getString(2)?.takeUnless(String::isEmpty), rows.getInt(3) != 0)
        }
    }

    private fun apply(expectedEpoch: String, edit: TaskSyncEdit): TaskSyncResponse = transaction { database ->
        val currentEpoch = epoch(database) ?: return@transaction TaskSyncResponse("")
        if (expectedEpoch != currentEpoch) return@transaction TaskSyncResponse(currentEpoch)
        require(edit.operation.length in 1..100 && edit.id.length in 1..100 && edit.base >= 0)
        val fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(edit).toByteArray()))
        database.prepareStatement("SELECT fingerprint, revision FROM sync_task_receipts WHERE id=?").use {
            it.setString(1, edit.operation)
            it.executeQuery().use { rows ->
                if (rows.next()) {
                    require(rows.getString(1) == fingerprint) { "Запрос уже использован для другой правки" }
                    return@transaction TaskSyncResponse(currentEpoch, revision = rows.getLong(2))
                }
            }
        }
        val current = change(database, edit.id)
        if (edit.task == null && hasRow(database, "SELECT 1 FROM attachments WHERE owner=?", "task:" + edit.id)) {
            return@transaction TaskSyncResponse(currentEpoch, conflict = current.copy(task = null, blocked = true))
        }
        if (current.revision != edit.base || current.blocked || (edit.task != null && !taskAvailable(database, edit.task, edit.id))) {
            return@transaction TaskSyncResponse(currentEpoch, conflict = current)
        }
        val task = edit.task
        if (task == null) {
            database.prepareStatement("DELETE FROM tasks WHERE id=?").use { it.setString(1, edit.id); it.executeUpdate() }
            database.prepareStatement("INSERT OR REPLACE INTO deleted_tasks(id,deleted) VALUES(?,?)").use {
                it.setString(1, edit.id); it.setLong(2, System.currentTimeMillis()); it.executeUpdate()
            }
            if (change(database, edit.id).revision == 0L) database.prepareStatement(
                "INSERT INTO sync_task_changes(taskId,deleted) VALUES(?,1)",
            ).use { it.setString(1, edit.id); it.executeUpdate() }
        } else {
            database.prepareStatement("INSERT INTO tasks(id,day,payload) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET day=excluded.day,payload=excluded.payload").use {
                it.setString(1, task.id); it.setLong(2, task.dateEpochDay); it.setString(3, Json.encodeToString(task)); it.executeUpdate()
            }
            database.prepareStatement("DELETE FROM deleted_tasks WHERE id=?").use { it.setString(1, task.id); it.executeUpdate() }
        }
        val revision = change(database, edit.id).revision
        database.prepareStatement("INSERT INTO sync_task_receipts(id,fingerprint,revision) VALUES(?,?,?)").use {
            it.setString(1, edit.operation); it.setString(2, fingerprint); it.setLong(3, revision); it.executeUpdate()
        }
        TaskSyncResponse(currentEpoch, revision = revision)
    }

    private fun change(database: Connection, id: String): TaskSyncChange = database.prepareStatement("""
        SELECT j.sequence, t.payload
        FROM (SELECT ? AS id) r LEFT JOIN sync_task_changes j ON r.id=j.taskId LEFT JOIN tasks t ON r.id=t.id
    """).use {
        it.setString(1, id)
        it.executeQuery().use { rows ->
            check(rows.next())
            val task = rows.getString(2)?.let { value -> Json.decodeFromString<TaskEntity>(value) }
            val blocked = task != null && !taskAvailable(database, task, id)
            TaskSyncChange(id, rows.getLong(1), task.takeUnless { blocked }, blocked)
        }
    }

    private fun taskAvailable(database: Connection, task: TaskEntity, id: String): Boolean {
        if (!portableTask(task, id)) return false
        val category = task.customCategoryId ?: return true
        return database.prepareStatement("SELECT 1 FROM task_categories WHERE id=?").use {
            it.setString(1, category)
            it.executeQuery().use { rows -> rows.next() }
        }
    }

    private fun epoch(database: Connection): String? = database.createStatement().use {
        it.executeQuery("SELECT value FROM preferences WHERE key='sync.task.epoch'").use { rows -> if (rows.next()) rows.getString(1) else null }
    }

    private fun connect() = DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").apply {
        createStatement().use { it.execute("PRAGMA busy_timeout=5000") }
    }

    private fun <T> transaction(action: (Connection) -> T): T = connect().use { database ->
        database.createStatement().use { it.execute("BEGIN IMMEDIATE") }
        try {
            val result = action(database)
            database.createStatement().use { it.execute("COMMIT") }
            result
        } catch (error: Exception) {
            runCatching { database.createStatement().use { it.execute("ROLLBACK") } }
            throw error
        }
    }
}

internal fun portableTask(task: TaskEntity, id: String): Boolean = task.id == id && id.length in 1..100 &&
    task.title.isNotBlank() && task.title.length <= 500 && task.description.length <= 100_000 &&
    task.durationDays in 0..366 && task.seriesId == null && task.occurrenceDay == null &&
    task.repeatRule == "NONE" && !task.cancelled &&
    TaskChecklist.valid(task.checklistData) && runCatching {
        LocalDate.ofEpochDay(task.dateEpochDay).year in 1..9999 && LocalDate.ofEpochDay(task.endDay()).year in 1..9999
    }.getOrDefault(false)
