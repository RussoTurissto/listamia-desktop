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

class DiaryStore(private val path: Path) {
    private val json = Json { encodeDefaults = true }
    init {
        Files.createDirectories(path.toAbsolutePath().parent)
        Class.forName("org.sqlite.JDBC")
        connection().use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA journal_mode=WAL")
                val version = s.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) }
                require(version in 0..3) { "Версия базы данных не поддерживается" }
                if(version in 1..2) backupBeforeUpgrade(c, version)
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
                    s.execute("PRAGMA user_version=3")
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    // SQLite itself snapshots WAL-backed data. A failed backup aborts the migration.
    private fun backupBeforeUpgrade(c:Connection, version:Int) {
        val backup=path.toAbsolutePath().resolveSibling((if (version == 1) "diary.pre-rc5-" else "diary.pre-0.2.3-")+System.currentTimeMillis()+"-"+java.util.UUID.randomUUID().toString().take(8)+".db")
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
    fun categories(): List<DiaryCategory> = connection().use { c ->
        c.createStatement().use { statement ->
            statement.executeQuery("SELECT id,title,color FROM task_categories WHERE hidden=0 ORDER BY position,id").use { rows ->
                buildList {
                    while (rows.next()) add(DiaryCategory(rows.getString(1), rows.getString(2), rows.getObject(3)?.let { rows.getInt(3) }))
                }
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

    fun tasks(): List<TaskEntity> = connection().use { c ->
        c.prepareStatement("SELECT payload FROM tasks ORDER BY day,id").use { p ->
            p.executeQuery().use { r -> buildList { while (r.next()) add(json.decodeFromString<TaskEntity>(r.getString(1))) } }
        }
    }
    fun save(task: TaskEntity, changes: AttachmentChanges = AttachmentChanges()) {
        require(task.title.isNotBlank() && task.title.length <= 500 && task.description.length <= 100000)
        require(LocalDate.ofEpochDay(task.dateEpochDay).year in 1..9999)
        require(task.durationDays in 0..3660 && Recurrence.validPattern(task.repeatRule, task.repeatInterval, task.repeatDays))
        require(TaskChecklist.valid(task.checklistData))
        connection().use { c ->
            c.autoCommit = false
            try {
                c.prepareStatement("INSERT INTO tasks(id,day,payload) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET day=excluded.day,payload=excluded.payload").use {
                    it.setString(1, task.id); it.setLong(2, task.dateEpochDay); it.setString(3, json.encodeToString(task)); it.executeUpdate()
                }
                c.prepareStatement("DELETE FROM deleted_tasks WHERE id=?").use { it.setString(1,task.id); it.executeUpdate() }
                applyAttachments(c,"task:"+task.id,changes)
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    fun delete(task: TaskEntity, now: Long = System.currentTimeMillis()) {
        if (task.seriesId != null) {
            save(task.copy(cancelled = true, updatedAtEpochMillis = now))
            return
        }
        connection().use { c ->
            c.autoCommit = false
            try {
                c.prepareStatement("DELETE FROM tasks WHERE id=?").use { it.setString(1,task.id); it.executeUpdate() }
                c.prepareStatement("DELETE FROM attachments WHERE owner=?").use { it.setString(1,"task:"+task.id); it.executeUpdate() }
                c.prepareStatement("INSERT INTO deleted_tasks(id,deleted) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET deleted=excluded.deleted").use {
                    it.setString(1,task.id); it.setLong(2,now); it.executeUpdate()
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    fun note(day: Long): DailyNoteEntity? = connection().use { c ->
        c.prepareStatement("SELECT content,updated FROM daily_notes WHERE day=?").use { p ->
            p.setLong(1,day)
            p.executeQuery().use { r -> if (r.next()) DailyNoteEntity(day,r.getString(1),r.getLong(2)) else null }
        }
    }
    fun saveNote(note: DailyNoteEntity,changes:AttachmentChanges=AttachmentChanges()) {
        require(note.content.length <= 100000)
        connection().use { c ->
            c.autoCommit=false
            try {
                c.prepareStatement("INSERT INTO daily_notes(day,content,updated) VALUES(?,?,?) ON CONFLICT(day) DO UPDATE SET content=excluded.content,updated=excluded.updated").use {
                    it.setLong(1,note.dateEpochDay); it.setString(2,note.content); it.setLong(3,note.updatedAtEpochMillis); it.executeUpdate()
                }
                applyAttachments(c,"note:"+note.dateEpochDay,changes)
                c.commit()
            } catch(e:Exception){c.rollback();throw e}
        }
    }
    fun deleteNote(day:Long) {
        connection().use { c ->
            c.autoCommit=false
            try {
                c.prepareStatement("DELETE FROM daily_notes WHERE day=?").use{it.setLong(1,day);it.executeUpdate()}
                c.prepareStatement("DELETE FROM attachments WHERE owner=?").use{it.setString(1,"note:"+day);it.executeUpdate()}
                c.commit()
            } catch(e:Exception){c.rollback();throw e}
        }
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
