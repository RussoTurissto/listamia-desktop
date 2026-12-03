package com.listamia.app.data

import com.listamia.app.domain.Recurrence
import com.listamia.app.domain.TaskChecklist
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.time.LocalDate

internal class NoteChangedWhileEditing : IllegalStateException(
    "Заметка изменилась на другом устройстве. Ваш черновик остаётся в редакторе.",
)

class DiaryStore(private val path: Path) {
    internal val taskSync by lazy { WindowsTaskSync(path) }
    internal val localProfile: Path get() = path.toAbsolutePath().parent
    private val json = Json { encodeDefaults = true }
    init {
        Files.createDirectories(path.toAbsolutePath().parent)
        Class.forName("org.sqlite.JDBC")
        connection().use { c ->
            val version = c.createStatement().use { s ->
                s.execute("PRAGMA journal_mode=WAL")
                val version = s.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) }
                require(version in 0..7) { "Версия базы данных не поддерживается" }
                if(version in 1..6) backupBeforeUpgrade(c, version)
                version
            }
            c.autoCommit = false
            try {
                c.createStatement().use { s ->
                    s.execute("CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY NOT NULL, day INTEGER NOT NULL, payload TEXT NOT NULL)")
                    s.execute("CREATE INDEX IF NOT EXISTS tasks_day ON tasks(day)")
                    s.execute("CREATE TABLE IF NOT EXISTS daily_notes(day INTEGER PRIMARY KEY NOT NULL, content TEXT NOT NULL, updated INTEGER NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS preferences(key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS deleted_tasks(id TEXT PRIMARY KEY NOT NULL, deleted INTEGER NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS attachments(id TEXT PRIMARY KEY NOT NULL, owner TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, bytes INTEGER NOT NULL, added INTEGER NOT NULL, data BLOB NOT NULL)")
                    s.execute("CREATE INDEX IF NOT EXISTS attachments_owner ON attachments(owner)")
                    s.execute("CREATE TABLE IF NOT EXISTS delivered_reminders(id TEXT PRIMARY KEY NOT NULL, due INTEGER NOT NULL)")
                    s.execute("""CREATE TABLE IF NOT EXISTS task_categories (
                        id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, color INTEGER,
                        icon TEXT NOT NULL DEFAULT 'folder', position INTEGER NOT NULL, hidden INTEGER NOT NULL DEFAULT 0
                    )""")
                    s.execute("INSERT OR IGNORE INTO task_categories(id,title,icon,position) VALUES ('WORK','Работа','folder',0),('PERSONAL','Личные','notebook',1)")
                    s.execute("CREATE TABLE IF NOT EXISTS sync_journal_state(id INTEGER PRIMARY KEY NOT NULL, enabled INTEGER NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS sync_task_changes(sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, taskId TEXT NOT NULL, deleted INTEGER NOT NULL)")
                    s.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_sync_task_changes_taskId ON sync_task_changes(taskId)")
                    for ((action, row, deleted) in listOf(Triple("INSERT", "NEW", 0), Triple("UPDATE", "NEW", 0), Triple("DELETE", "OLD", 1))) {
                        s.execute("""CREATE TRIGGER IF NOT EXISTS sync_tasks_$action AFTER $action ON tasks
                            WHEN EXISTS (SELECT 1 FROM sync_journal_state WHERE id=1 AND enabled=1)
                            BEGIN
                                DELETE FROM sync_task_changes WHERE taskId=$row.id;
                                INSERT INTO sync_task_changes(taskId,deleted) VALUES($row.id,$deleted);
                            END""")
                    }
                    s.execute("CREATE TABLE IF NOT EXISTS sync_task_receipts(id TEXT PRIMARY KEY NOT NULL, fingerprint TEXT NOT NULL, revision INTEGER NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS sync_note_changes(sequence INTEGER PRIMARY KEY AUTOINCREMENT, day INTEGER NOT NULL UNIQUE)")
                    for ((action, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
                        s.execute("""CREATE TRIGGER IF NOT EXISTS sync_notes_$action AFTER $action ON daily_notes
                            WHEN EXISTS (SELECT 1 FROM sync_journal_state WHERE id=1 AND enabled=1)
                            BEGIN
                                DELETE FROM sync_note_changes WHERE day=$row.day;
                                INSERT INTO sync_note_changes(day) VALUES($row.day);
                            END""")
                    }
                    if (version < 6) s.executeUpdate("""INSERT OR IGNORE INTO sync_note_changes(day)
                        SELECT day FROM daily_notes WHERE EXISTS (SELECT 1 FROM sync_journal_state WHERE id=1 AND enabled=1)
                        ORDER BY day""")
                    s.execute("CREATE TABLE IF NOT EXISTS sync_attachment_retired(id TEXT PRIMARY KEY NOT NULL)")
                    s.execute("""CREATE TRIGGER IF NOT EXISTS sync_attachment_deleted AFTER DELETE ON attachments
                        WHEN EXISTS (SELECT 1 FROM sync_journal_state WHERE id=1 AND enabled=1)
                        BEGIN INSERT OR IGNORE INTO sync_attachment_retired(id) VALUES(OLD.id); END""")
                    s.execute("PRAGMA user_version=7")
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    // SQLite itself snapshots WAL-backed data. A failed backup aborts the migration.
    private fun backupBeforeUpgrade(c:Connection, version:Int) {
        val prefix = when (version) {
            1 -> "diary.pre-rc5-"
            2 -> "diary.pre-0.2.3-"
            3 -> "diary.pre-schema-4-"
            4 -> "diary.pre-schema-5-"
            5 -> "diary.pre-schema-6-"
            else -> "diary.pre-schema-7-"
        }
        val backup=path.toAbsolutePath().resolveSibling(prefix+System.currentTimeMillis()+"-"+java.util.UUID.randomUUID().toString().take(8)+".db")
        val temp=backup.resolveSibling(backup.fileName.toString()+".tmp")
        try {
            c.prepareStatement("VACUUM INTO ?").use{p->p.setString(1,temp.toString());p.execute()}
            DriverManager.getConnection("jdbc:sqlite:"+temp).use{copy->
                copy.createStatement().use{s->s.executeQuery("PRAGMA quick_check").use{r->require(r.next()&&r.getString(1)=="ok"){"Резервная копия не прошла проверку"}}}
            }
            try{Files.move(temp,backup,java.nio.file.StandardCopyOption.ATOMIC_MOVE)}
            catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(temp,backup)}
        }catch(e:Exception){Files.deleteIfExists(temp);throw IllegalStateException("Не удалось создать резервную копию перед обновлением базы",e)}
    }
    private fun connection(): Connection = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath()).apply {
        createStatement().use { it.execute("PRAGMA busy_timeout=5000") }
    }

    internal fun writeBackup(destination: Path) {
        require(destination.toAbsolutePath().normalize() != path.toAbsolutePath().normalize()) { "Выберите файл отдельно от дневника" }
        DiaryBackup.write(destination) { snapshot ->
            connection().use { database ->
                database.prepareStatement("VACUUM INTO ?").use { statement ->
                    statement.setString(1, snapshot.toString())
                    statement.execute()
                }
            }
        }
    }

    internal fun writePortableBackup(destination: Path) = connection().use {
        PortableDiaryBackup.write(destination, it)
    }

    internal fun restoreBackup(backup: VerifiedDiaryBackup): Path {
        val safety = path.toAbsolutePath().resolveSibling("diary.before-restore-${java.util.UUID.randomUUID()}.zip")
        connection().use { database ->
            database.createStatement().use { it.execute("PRAGMA trusted_schema=OFF") }
            database.prepareStatement("ATTACH DATABASE ? AS restored").use {
                it.setString(1, backup.snapshot.toUri().toASCIIString() + "?mode=ro")
                it.execute()
            }
            database.createStatement().use { it.execute("BEGIN IMMEDIATE") }
            try {
                writeBackup(safety)
                database.createStatement().use { statement ->
                    statement.executeUpdate("DELETE FROM main.sync_journal_state")
                    statement.executeUpdate("DELETE FROM main.sync_task_changes")
                    statement.executeUpdate("DELETE FROM main.sync_task_receipts")
                    statement.executeUpdate("DELETE FROM main.sync_note_changes")
                    statement.executeUpdate("DELETE FROM main.sync_attachment_retired")
                    statement.executeUpdate("DELETE FROM main.preferences WHERE key='sync.task.epoch'")
                    for ((table, columns) in DiaryBackup.tables) {
                        val preserve = when {
                            table != "preferences" -> ""
                            backup.preservePlatformSettings -> " WHERE key='${PortableDiaryBackup.TEMPLATES}'"
                            else -> " WHERE key NOT LIKE 'backup.%' AND key NOT LIKE 'sync.%'"
                        }
                        statement.executeUpdate("DELETE FROM main.$table$preserve")
                        statement.executeUpdate("INSERT INTO main.$table($columns) SELECT $columns FROM restored.$table$preserve")
                    }
                    statement.execute("COMMIT")
                }
            } catch (error: Exception) {
                runCatching { database.createStatement().use { it.execute("ROLLBACK") } }
                    .exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
        }
        return safety
    }
    fun categories(): List<DiaryCategory> = connection().use { categories(it) }
    private fun categories(c:Connection):List<DiaryCategory> =
        c.createStatement().use { statement ->
            statement.executeQuery("SELECT id,title,color FROM task_categories WHERE hidden=0 ORDER BY position,id").use { rows ->
                buildList {
                    while (rows.next()) add(DiaryCategory(rows.getString(1), rows.getString(2), rows.getObject(3)?.let { rows.getInt(3) }))
                }
            }
        }

    fun saveCategory(category: DiaryCategory) {
        val title = category.title.trim()
        require(title.length in 1..40 && title.none { it.isISOControl() }) { "Введите название от 1 до 40 символов" }
        require(category.color == null || category.color ushr 24 == 255) { "Цвет категории должен быть непрозрачным" }
        require(category.builtIn || java.util.UUID.fromString(category.id).toString() == category.id)
        connection().use { c ->
            c.autoCommit = false
            try {
                c.createStatement().use { stmt ->
                    stmt.executeQuery("SELECT id,title FROM task_categories").use { rows ->
                        var otherCount = 0
                        while (rows.next()) if (rows.getString(1) != category.id) {
                            require(!rows.getString(2).equals(title, ignoreCase=true)) { "Такое название уже есть" }
                            otherCount++
                        }
                        require(otherCount < 50) { "Можно создать до 50 категорий" }
                    }
                }
                c.prepareStatement("""INSERT INTO task_categories(id,title,color,position)
                    SELECT ?,?,?,COALESCE(MAX(position),-1)+1 FROM task_categories WHERE true
                    ON CONFLICT(id) DO UPDATE SET title=excluded.title,color=excluded.color""").use { p ->
                    p.setString(1, category.id)
                    p.setString(2, title)
                    p.setObject(3, category.color)
                    p.executeUpdate()
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }

    fun removeCategory(source: String, target: DiaryCategory) {
        require(source != target.id && TaskCategory.entries.none { it.name == source })
        connection().use { c ->
            c.autoCommit = false
            try {
                c.prepareStatement("SELECT 1 FROM task_categories WHERE id=?").use { p ->
                    p.setString(1, target.id)
                    p.executeQuery().use { require(it.next()) { "Категория назначения не найдена" } }
                }
                c.prepareStatement("""UPDATE tasks SET payload=json_set(payload,'$.category',?,
                    '$.customCategoryId',?,'$.updatedAtEpochMillis',?) WHERE json_extract(payload,'$.customCategoryId')=?""").use { p ->
                    p.setString(1, if (target.builtIn) target.id else TaskCategory.PERSONAL.name)
                    p.setString(2, target.id.takeUnless { target.builtIn })
                    p.setLong(3, System.currentTimeMillis())
                    p.setString(4, source)
                    p.executeUpdate()
                }
                c.prepareStatement("DELETE FROM task_categories WHERE id=?").use { p ->
                    p.setString(1, source)
                    require(p.executeUpdate() == 1) { "Категория не найдена" }
                }
                c.createStatement().use { statement ->
                    statement.executeUpdate("""WITH ordered AS MATERIALIZED
                        (SELECT id, row_number() OVER (ORDER BY position,id)-1 AS rank FROM task_categories)
                        UPDATE task_categories SET position=(SELECT rank FROM ordered WHERE ordered.id=task_categories.id)""")
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }

    fun tasks(): List<TaskEntity> = connection().use { tasks(it) }
    private fun tasks(c: Connection): List<TaskEntity> {
        return c.prepareStatement("SELECT payload FROM tasks ORDER BY day,id").use { p ->
            p.executeQuery().use { r -> buildList { while (r.next()) add(json.decodeFromString<TaskEntity>(r.getString(1))) } }
        }
    }
    fun save(task: TaskEntity, changes: AttachmentChanges = AttachmentChanges(), expected: TaskEntity? = null) {
        require(task.title.isNotBlank() && task.title.length <= 500 && task.description.length <= 100000)
        require(LocalDate.ofEpochDay(task.dateEpochDay).year in 1..9999)
        require(task.durationDays in 0..3660 && Recurrence.validPattern(task.repeatRule, task.repeatInterval, task.repeatDays))
        require(TaskChecklist.valid(task.checklistData))
        connection().use { c ->
            c.autoCommit = false
            try {
                if (expected != null && expected.seriesId == null) requireCurrent(c, expected)
                c.prepareStatement("INSERT INTO tasks(id,day,payload) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET day=excluded.day,payload=excluded.payload").use {
                    it.setString(1, task.id); it.setLong(2, task.dateEpochDay); it.setString(3, json.encodeToString(task)); it.executeUpdate()
                }
                c.prepareStatement("DELETE FROM deleted_tasks WHERE id=?").use { it.setString(1,task.id); it.executeUpdate() }
                applyAttachments(c,"task:"+task.id,changes)
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    fun delete(task: TaskEntity, now: Long = System.currentTimeMillis(), ensureCurrent: Boolean = false) {
        if (task.seriesId != null) {
            save(task.copy(cancelled = true, updatedAtEpochMillis = now))
            return
        }
        connection().use { c ->
            c.autoCommit = false
            try {
                if (ensureCurrent) requireCurrent(c, task)
                c.prepareStatement("DELETE FROM tasks WHERE id=?").use { it.setString(1,task.id); it.executeUpdate() }
                c.prepareStatement("DELETE FROM attachments WHERE owner=?").use { it.setString(1,"task:"+task.id); it.executeUpdate() }
                c.prepareStatement("INSERT INTO deleted_tasks(id,deleted) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET deleted=excluded.deleted").use {
                    it.setString(1,task.id); it.setLong(2,now); it.executeUpdate()
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    private fun requireCurrent(c: Connection, expected: TaskEntity) {
        val current = c.prepareStatement("SELECT payload FROM tasks WHERE id=?").use { statement ->
            statement.setString(1, expected.id)
            statement.executeQuery().use { rows -> if (rows.next()) json.decodeFromString<TaskEntity>(rows.getString(1)) else null }
        }
        val overdueDisplay = current?.status == TaskStatus.PLANNED && expected.status == TaskStatus.NOT_DONE &&
            current.copy(status = TaskStatus.NOT_DONE) == expected
        require(current == expected || overdueDisplay) { "Задача изменилась на другом устройстве. Откройте её заново." }
    }
    fun note(day: Long): DailyNoteEntity? = connection().use { note(it, day) }

    private fun note(c: Connection, day: Long): DailyNoteEntity? =
        c.prepareStatement("SELECT content,updated FROM daily_notes WHERE day=?").use { p ->
            p.setLong(1,day)
            p.executeQuery().use { r -> if (r.next()) DailyNoteEntity(day,r.getString(1),r.getLong(2)) else null }
        }
    fun saveNote(note: DailyNoteEntity, changes: AttachmentChanges = AttachmentChanges(), expectedContent: String? = null) {
        require(note.content.length <= 100000)
        connection().use { c ->
            c.autoCommit=false
            try {
                checkNoteContent(c, note.dateEpochDay, expectedContent)
                c.prepareStatement("INSERT INTO daily_notes(day,content,updated) VALUES(?,?,?) ON CONFLICT(day) DO UPDATE SET content=excluded.content,updated=excluded.updated").use {
                    it.setLong(1,note.dateEpochDay); it.setString(2,note.content); it.setLong(3,note.updatedAtEpochMillis); it.executeUpdate()
                }
                applyAttachments(c,"note:"+note.dateEpochDay,changes)
                c.commit()
            } catch(e:Exception){c.rollback();throw e}
        }
    }
    fun deleteNote(day:Long, expectedContent: String? = null) {
        connection().use { c ->
            c.autoCommit=false
            try {
                checkNoteContent(c, day, expectedContent)
                c.prepareStatement("DELETE FROM daily_notes WHERE day=?").use{it.setLong(1,day);it.executeUpdate()}
                c.prepareStatement("DELETE FROM attachments WHERE owner=?").use{it.setString(1,"note:"+day);it.executeUpdate()}
                c.commit()
            } catch(e:Exception){c.rollback();throw e}
        }
    }

    private fun checkNoteContent(c: Connection, day: Long, expected: String?) {
        if (expected != null && note(c, day)?.content.orEmpty() != expected) throw NoteChangedWhileEditing()
    }

    /** One query for the entire diary; no per-row database reads while rendering. */
    fun taskAttachmentCounts(): Map<String, Int> = connection().use { taskAttachmentCounts(it) }
    private fun taskAttachmentCounts(c:Connection):Map<String,Int> =
        c.prepareStatement("SELECT owner,count(*) FROM attachments WHERE owner LIKE 'task:%' GROUP BY owner").use { p ->
            p.executeQuery().use { r -> buildMap { while(r.next()) put(r.getString(1).removePrefix("task:"),r.getInt(2)) } }
        }

    /** One consistent read transaction; called on Dispatchers.IO, not from click handlers. */
    internal fun readDaySnapshot(day:LocalDate):DiaryDaySnapshot = connection().use { c ->
        c.autoCommit=false
        try {
            val result=DiaryDaySnapshot(day,tasks(c),categories(c),taskAttachmentCounts(c),
                note(c,day.toEpochDay())?.content.orEmpty())
            c.commit()
            result
        } catch(e:Exception) { c.rollback(); throw e }
    }

    internal data class ReviewChange(val before: TaskEntity?, val visibleBefore: TaskEntity, val after: TaskEntity)

    private fun putReview(c: Connection, task: TaskEntity) {
        c.prepareStatement("INSERT INTO tasks(id,day,payload) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET day=excluded.day,payload=excluded.payload").use {
            it.setString(1,task.id); it.setLong(2,task.dateEpochDay); it.setString(3,json.encodeToString(task)); it.executeUpdate()
        }
        c.prepareStatement("DELETE FROM deleted_tasks WHERE id=?").use { it.setString(1,task.id); it.executeUpdate() }
    }

    /** Atomic review of still-current tasks; attachment ownership never changes. */
    internal fun reviewUnfinished(selected: List<TaskEntity>, status: TaskStatus? = null,
        destination: LocalDate? = null, now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
        stamp: Long = System.currentTimeMillis()): List<ReviewChange> = connection().use { c ->
        require(selected.isNotEmpty())
        require((status == null) != (destination == null))
        require(status == null || status in setOf(TaskStatus.DONE,TaskStatus.MISSED))
        require(destination == null || destination >= now.toLocalDate())
        c.autoCommit = false
        try {
            val rows = tasks(c)
            val stored = rows.associateBy { it.id }
            val current = Recurrence.unfinished(rows,now).associateBy { it.id }
            val changes = selected.distinctBy { it.id }.mapNotNull { expected ->
                val latest = current[expected.id]
                require(latest == expected) { "Задача изменилась. Обновите список." }
                val task = requireNotNull(latest)
                if (destination?.toEpochDay() == task.dateEpochDay) return@mapNotNull null
                val next = if (destination != null) com.listamia.app.domain.TaskMove.moved(task,destination.toEpochDay(),stamp)
                    else task.copy(status=requireNotNull(status),updatedAtEpochMillis=stamp)
                ReviewChange(stored[task.id],task,next)
            }
            require(changes.isNotEmpty()) { "Выберите другую дату" }
            changes.forEach { putReview(c,it.after) }
            c.commit()
            changes
        } catch(e: Exception) { c.rollback(); throw e }
    }

    internal fun undoReview(changes: List<ReviewChange>, stamp: Long = System.currentTimeMillis()) = connection().use { c ->
        c.autoCommit = false
        try {
            val current = tasks(c).associateBy { it.id }
            require(changes.isNotEmpty() && changes.all { current[it.after.id] == it.after }) {
                "Задачи уже изменились. Отмена недоступна."
            }
            changes.forEach { change ->
                if (change.before == null) {
                    // A generated instance can be removed only if its original series
                    // still produces that instance and no attachment would be lost.
                    val before = change.visibleBefore
                    val series = before.seriesId?.let(current::get)
                    val occurrence = before.occurrenceDay
                    require(series != null && occurrence != null &&
                        Recurrence.matches(series,LocalDate.ofEpochDay(occurrence)) &&
                        Recurrence.instance(series,occurrence).copy(status=before.status) == before) {
                        "Серия изменилась. Отмена недоступна."
                    }
                    val count = c.prepareStatement("SELECT count(*) FROM attachments WHERE owner=?").use { p ->
                        p.setString(1,"task:"+before.id); p.executeQuery().use { r -> r.next(); r.getInt(1) }
                    }
                    require(count == 0) { "У задачи появились вложения. Отмена недоступна." }
                    c.prepareStatement("DELETE FROM tasks WHERE id=?").use { p -> p.setString(1,before.id); p.executeUpdate() }
                } else putReview(c,change.before.copy(updatedAtEpochMillis=stamp))
            }
            c.commit()
        } catch(e: Exception) { c.rollback(); throw e }
    }

    fun attachments(owner:String):List<AttachmentEntity> = connection().use { c ->
        c.prepareStatement("SELECT id,owner,name,mime,bytes,added FROM attachments WHERE owner=? ORDER BY added,id").use { p ->
            p.setString(1,owner)
            p.executeQuery().use { r -> buildList { while(r.next())add(AttachmentEntity(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5),r.getLong(6))) } }
        }
    }
    fun exportAttachment(owner:String,id:String,destination:Path) {
        connection().use { c ->
            c.prepareStatement("SELECT data,bytes FROM attachments WHERE owner=? AND id=?").use { p ->
                p.setString(1,owner);p.setString(2,id)
                p.executeQuery().use { r ->
                    require(r.next()){"Вложение не найдено"}
                    val bytes=r.getLong(2)
                    require(bytes in 0..AttachmentChanges.MAX_FILE)
                    r.getBinaryStream(1).use { input ->
                        Files.newOutputStream(destination,java.nio.file.StandardOpenOption.CREATE_NEW,java.nio.file.StandardOpenOption.WRITE).use { out ->
                            val count=input.copyTo(out)
                            require(count==bytes){"Неполное вложение"}
                        }
                    }
                }
            }
        }
    }
    private fun applyAttachments(c:Connection,owner:String,changes:AttachmentChanges) {
        if(changes.add.isEmpty()&&changes.remove.isEmpty()&&changes.rename.isEmpty())return
        require(changes.add.size<=AttachmentChanges.MAX_COUNT)
        changes.remove.forEach { id -> c.prepareStatement("DELETE FROM attachments WHERE owner=? AND id=?").use { p->p.setString(1,owner);p.setString(2,id);p.executeUpdate() } }
        changes.rename.forEach { (id,name) ->
            require(AttachmentChanges.validName(name))
            c.prepareStatement("UPDATE attachments SET name=? WHERE owner=? AND id=?").use{p->p.setString(1,name);p.setString(2,owner);p.setString(3,id);require(p.executeUpdate()==1){"Вложение не найдено"}}
        }
        val existing=c.prepareStatement("SELECT count(*),coalesce(sum(bytes),0) FROM attachments WHERE owner=?").use { p->p.setString(1,owner);p.executeQuery().use{it.next();it.getInt(1) to it.getLong(2)} }
        require(existing.first+changes.add.size<=AttachmentChanges.MAX_COUNT){"Не более 20 вложений"}
        var total=existing.second
        changes.add.forEach { item ->
            require(AttachmentChanges.validName(item.name))
            require(Files.isRegularFile(item.path,java.nio.file.LinkOption.NOFOLLOW_LINKS)){"Файл недоступен"}
            val bytes=Files.newInputStream(item.path).use{it.readNBytes((AttachmentChanges.MAX_FILE+1).toInt())}
            require(bytes.size.toLong()<=AttachmentChanges.MAX_FILE){"Файл больше 50 МБ"}
            total+=bytes.size
            require(total<=AttachmentChanges.MAX_TOTAL){"Общий объём вложений больше 200 МБ"}
            c.prepareStatement("INSERT INTO attachments(id,owner,name,mime,bytes,added,data) VALUES(?,?,?,?,?,?,?)").use{p->
                p.setString(1,item.id);p.setString(2,owner);p.setString(3,item.name);p.setString(4,item.mime);p.setLong(5,bytes.size.toLong());p.setLong(6,System.currentTimeMillis());p.setBytes(7,bytes);p.executeUpdate()
            }
        }
    }
    fun markReminder(id:String,due:Long):Boolean=connection().use { c ->
        c.prepareStatement("INSERT OR IGNORE INTO delivered_reminders(id,due) VALUES(?,?)").use{p->p.setString(1,id);p.setLong(2,due);p.executeUpdate()==1}
    }
    fun preference(key: String): String? = connection().use { c ->
        c.prepareStatement("SELECT value FROM preferences WHERE key=?").use { p ->
            p.setString(1,key); p.executeQuery().use { r -> if(r.next()) r.getString(1) else null }
        }
    }
    fun setPreference(key:String,value:String)=setPreferences(mapOf(key to value))
    fun setPreferences(values:Map<String,String>) {
        connection().use{c->
            c.autoCommit=false
            try{
                c.prepareStatement("INSERT INTO preferences(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value").use{p->
                    values.forEach{(key,value)->p.setString(1,key);p.setString(2,value);p.addBatch()}
                    p.executeBatch()
                }
                c.commit()
            }catch(e:Exception){c.rollback();throw e}
        }
    }
    companion object {
        fun defaultPath(): Path {
            // Never store user data in the jpackage installation directory.
            val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            val directory = if (local != null) Path.of(local, "ListamiaData")
                else Path.of(System.getProperty("user.home"), ".local", "share", "Listamia")
            return directory.resolve("diary.db")
        }
    }
}
