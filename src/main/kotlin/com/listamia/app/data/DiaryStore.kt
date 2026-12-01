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
                require(version in 0..1) { "Версия базы данных не поддерживается" }
            }
            c.autoCommit = false
            try {
                c.createStatement().use { s ->
                    s.execute("CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY NOT NULL, day INTEGER NOT NULL, payload TEXT NOT NULL)")
                    s.execute("CREATE INDEX IF NOT EXISTS tasks_day ON tasks(day)")
                    s.execute("CREATE TABLE IF NOT EXISTS daily_notes(day INTEGER PRIMARY KEY NOT NULL, content TEXT NOT NULL, updated INTEGER NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS preferences(key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                    s.execute("CREATE TABLE IF NOT EXISTS deleted_tasks(id TEXT PRIMARY KEY NOT NULL, deleted INTEGER NOT NULL)")
                    s.execute("PRAGMA user_version=1")
                }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e }
        }
    }
    private fun connection(): Connection = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath()).apply {
        createStatement().use { it.execute("PRAGMA busy_timeout=5000") }
    }
    fun tasks(): List<TaskEntity> = connection().use { c ->
        c.prepareStatement("SELECT payload FROM tasks ORDER BY day,id").use { p ->
            p.executeQuery().use { r -> buildList { while (r.next()) add(json.decodeFromString<TaskEntity>(r.getString(1))) } }
        }
    }
    fun save(task: TaskEntity) {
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
    fun saveNote(note: DailyNoteEntity) {
        require(note.content.length <= 100000)
        connection().use { c ->
            c.prepareStatement("INSERT INTO daily_notes(day,content,updated) VALUES(?,?,?) ON CONFLICT(day) DO UPDATE SET content=excluded.content,updated=excluded.updated").use {
                it.setLong(1,note.dateEpochDay); it.setString(2,note.content); it.setLong(3,note.updatedAtEpochMillis); it.executeUpdate()
            }
        }
    }
    fun preference(key: String): String? = connection().use { c ->
        c.prepareStatement("SELECT value FROM preferences WHERE key=?").use { p ->
            p.setString(1,key); p.executeQuery().use { r -> if(r.next()) r.getString(1) else null }
        }
    }
    fun setPreference(key: String,value: String) {
        connection().use { c -> c.prepareStatement("INSERT INTO preferences(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value").use {
            it.setString(1,key); it.setString(2,value); it.executeUpdate()
        } }
    }
    companion object {
        fun defaultPath(): Path {
            val root = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                ?: Path.of(System.getProperty("user.home"),".local","share")
            return root.resolve("Listamia").resolve("diary.db")
        }
    }
}
