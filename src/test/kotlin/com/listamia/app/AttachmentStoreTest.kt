package com.listamia.app
import com.listamia.app.data.*
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.*
class AttachmentStoreTest {
    @Test fun attachmentAndTaskAtomicAndRoundTrip(){
        val dir=Files.createTempDirectory("listamia-attachment-test")
        try{
            val store=DiaryStore(dir.resolve("diary.db"))
            val source=dir.resolve("тест.txt");Files.writeString(source,"Проверка")
            val pending=AttachmentChanges.stage(source,dir)
            val task=TaskEntity.create(LocalDate.of(2026,12,1),"Тест",TaskCategory.PERSONAL)
            store.save(task,AttachmentChanges(add=listOf(pending)))
            val owner="task:"+task.id
            assertEquals(1,store.attachments(owner).size)
            val exported=dir.resolve("export.txt");store.exportAttachment(owner,pending.id,exported)
            assertEquals("Проверка",Files.readString(exported))
            assertFails{store.exportAttachment("note:1",pending.id,dir.resolve("wrong"))}
            assertFails{store.save(task.copy(title="Не сохранять"),AttachmentChanges(rename=mapOf(pending.id to "../bad")))}
            assertEquals("Тест",store.tasks().single().title)
            store.save(task,AttachmentChanges(rename=mapOf(pending.id to "новое.txt")))
            assertEquals("новое.txt",store.attachments(owner).single().name)
            store.delete(task);assertTrue(store.attachments(owner).isEmpty())
        }finally{dir.toFile().deleteRecursively()}
    }
    @Test fun noteAndReminderRoundTrip(){
        val dir=Files.createTempDirectory("listamia-note-test")
        try{
            val store=DiaryStore(dir.resolve("diary.db"))
            val day=LocalDate.now().toEpochDay()
            store.saveNote(DailyNoteEntity(day,"Привет",1));assertEquals("Привет",store.note(day)?.content)
            assertTrue(store.markReminder("a",1));assertFalse(store.markReminder("a",1))
            store.deleteNote(day);assertNull(store.note(day))
        }finally{dir.toFile().deleteRecursively()}
    }
    @Test fun migrationPreservesSchemaOne(){
        val dir=Files.createTempDirectory("listamia-migrate-test")
        try{
            val db=dir.resolve("diary.db")
            Class.forName("org.sqlite.JDBC")
            java.sql.DriverManager.getConnection("jdbc:sqlite:"+db).use{c->c.createStatement().use{s->
                s.execute("CREATE TABLE preferences(key TEXT PRIMARY KEY NOT NULL,value TEXT NOT NULL)")
                s.execute("INSERT INTO preferences VALUES('theme','DARK')")
                s.execute("CREATE TABLE daily_notes(day INTEGER PRIMARY KEY NOT NULL,content TEXT NOT NULL,updated INTEGER NOT NULL)")
                s.execute("INSERT INTO daily_notes VALUES(123,'old',1)")
                s.execute("PRAGMA user_version=1")
            }}
            val store=DiaryStore(db);assertEquals("DARK",store.preference("theme"));assertEquals("old",store.note(123)?.content);assertTrue(store.attachments("note:123").isEmpty())
            val backup=Files.list(dir).use{stream->stream.filter{it.fileName.toString().startsWith("diary.pre-rc5-")&&it.fileName.toString().endsWith(".db")}.findFirst().orElseThrow()}
            java.sql.DriverManager.getConnection("jdbc:sqlite:"+backup).use{c->c.createStatement().use{s->
                s.executeQuery("PRAGMA user_version").use{assertTrue(it.next());assertEquals(1,it.getInt(1))}
                s.executeQuery("SELECT content FROM daily_notes WHERE day=123").use{assertTrue(it.next());assertEquals("old",it.getString(1))}
            }}
        }finally{dir.toFile().deleteRecursively()}
    }
}
