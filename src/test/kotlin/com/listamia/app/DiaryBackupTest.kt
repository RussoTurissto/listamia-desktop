package com.listamia.app

import com.listamia.app.data.AttachmentChanges
import com.listamia.app.data.DailyNoteEntity
import com.listamia.app.data.DiaryBackup
import com.listamia.app.data.DiaryCategory
import com.listamia.app.data.DiaryStore
import com.listamia.app.data.TaskCategory
import com.listamia.app.data.TaskEntity
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiaryBackupTest {
    @get:Rule val folder = TemporaryFolder()
    private val date = LocalDate.of(2026, 12, 3)

    @Test fun compatibleArchiveRestoresCategoryNoteAndOriginalMediaWithoutReplacingSettings() {
        val directory = folder.root.toPath()
        val from = DiaryStore(directory.resolve("from.db"))
        val to = DiaryStore(directory.resolve("to.db"))
        val category = DiaryCategory(java.util.UUID.randomUUID().toString(), "Проекты", 0xFF315444.toInt())
        from.saveCategory(category)
        val task = TaskEntity.create(date, "Задача проекта", TaskCategory.PERSONAL).copy(customCategoryId = category.id)
        from.save(task)
        val note = DailyNoteEntity(date.toEpochDay(), "Заметка с оригиналом", 17)
        val bytes = byteArrayOf(3, -1, 7, 0)
        val file = AttachmentChanges.stage(Files.write(directory.resolve("original.wav"), bytes), directory)
        from.saveNote(note, AttachmentChanges(add = listOf(file)))
        val archive = directory.resolve("portable.zip")
        from.writePortableBackup(archive)
        ZipFile(archive.toFile()).use { zip ->
            val metadata = zip.getInputStream(zip.getEntry("data.json")).use { it.readAllBytes().decodeToString() }
            assertTrue(metadata.contains("day:${note.dateEpochDay}"))
            assertTrue(metadata.contains("customCategory"))
        }
        to.setPreference("theme", "destination-theme")
        DiaryBackup.open(archive).use { copy ->
            assertTrue(copy.preservePlatformSettings)
            to.restoreBackup(copy)
        }
        assertEquals("destination-theme", to.preference("theme"))
        assertEquals(task, to.tasks().single())
        assertEquals(note, to.note(note.dateEpochDay))
        assertEquals(category, to.categories().single { it.id == category.id })
        val output = directory.resolve("restored.wav")
        to.exportAttachment("note:${note.dateEpochDay}", file.id, output)
        assertContentEquals(bytes, Files.readAllBytes(output))
    }

    @Test fun restorePreservesDiaryAndKeepsAValidatedSafetyCopy() {
        val directory = folder.root.toPath()
        val store = DiaryStore(directory.resolve("diary.db"))
        val archive = directory.resolve("copy.zip")
        val file = directory.resolve("photo.bin")
        val originalBytes = byteArrayOf(1, 7, 42, -1)
        Files.write(file, originalBytes)
        val attachment = AttachmentChanges.stage(file, directory)
        val task = TaskEntity.create(date, "Исходная задача", TaskCategory.WORK)
        store.save(task, AttachmentChanges(add = listOf(attachment)))
        store.saveNote(DailyNoteEntity(date.toEpochDay(), "Заметка", 123))
        store.setPreference("theme", "test-theme")
        store.writeBackup(archive)
        assertFails { store.writeBackup(archive) }
        store.save(task.copy(title = "Текущая версия"))
        store.setPreference("backup.folder", "safe-current")
        val safety = DiaryBackup.open(archive).use { copy ->
            assertEquals(1L, copy.preview.tasks)
            assertEquals(1L, copy.preview.notes)
            assertEquals(1L, copy.preview.attachments)
            store.restoreBackup(copy)
        }
        assertEquals("Исходная задача", store.tasks().single().title)
        assertEquals("Заметка", store.note(date.toEpochDay())?.content)
        assertEquals("test-theme", store.preference("theme"))
        assertEquals("safe-current", store.preference("backup.folder"))
        val extracted = directory.resolve("restored.bin")
        store.exportAttachment("task:${task.id}", attachment.id, extracted)
        assertContentEquals(originalBytes, Files.readAllBytes(extracted))
        DiaryBackup.open(safety).use { copy ->
            DriverManager.getConnection("jdbc:sqlite:${copy.snapshot.toUri()}?mode=ro").use { db ->
                db.createStatement().use { s -> s.executeQuery("SELECT payload FROM tasks").use {
                    assertTrue(it.next())
                    assertTrue(it.getString(1).contains("Текущая версия"))
                } }
            }
        }
    }

    @Test fun schemaThreeMigrationKeepsTasksAndMakesACopyBeforeWriting() {
        val directory = folder.root.toPath()
        val path = directory.resolve("diary.db")
        val task = TaskEntity.create(date, "Задача из 0.2.4", TaskCategory.WORK)
        DiaryStore(path).save(task)
        DriverManager.getConnection("jdbc:sqlite:$path").use { database ->
            database.createStatement().use { sql ->
                for (event in listOf("INSERT", "UPDATE", "DELETE")) sql.execute("DROP TRIGGER sync_tasks_$event")
                sql.execute("DROP TABLE sync_task_changes")
                sql.execute("DROP TABLE sync_journal_state")
                sql.execute("PRAGMA user_version=3")
            }
        }
        assertEquals(listOf(task), DiaryStore(path).tasks())
        val copy = Files.list(directory).use { files ->
            files.filter { it.fileName.toString().startsWith("diary.pre-schema-4-") }.toList().single()
        }
        DriverManager.getConnection("jdbc:sqlite:${copy.toUri()}?mode=ro").use { database ->
            database.createStatement().use { sql ->
                sql.executeQuery("PRAGMA user_version").use { assertTrue(it.next()); assertEquals(3, it.getInt(1)) }
                sql.executeQuery("SELECT id FROM tasks").use { assertTrue(it.next()); assertEquals(task.id, it.getString(1)) }
            }
        }
    }

    @Test fun damagedArchiveIsRejectedBeforeRestore() {
        val directory = folder.root.toPath()
        val store = DiaryStore(directory.resolve("diary.db"))
        val valid = directory.resolve("valid.zip")
        val corrupt = directory.resolve("corrupt.zip")
        store.save(TaskEntity.create(date, "Текущие данные", TaskCategory.WORK))
        store.writeBackup(valid)
        ZipFile(valid.toFile()).use { input ->
            ZipOutputStream(Files.newOutputStream(corrupt)).use { output ->
                for (entry in input.entries()) {
                    output.putNextEntry(ZipEntry(entry.name))
                    val content = input.getInputStream(entry).use { it.readAllBytes() }
                    if (entry.name == "windows-diary.db") content[content.lastIndex] = (content.last().toInt() xor 1).toByte()
                    output.write(content)
                    output.closeEntry()
                }
            }
        }
        assertFails { DiaryBackup.open(corrupt).close() }
        assertEquals("Текущие данные", store.tasks().single().title)
    }

    @Test fun taskJournalIsOptInTransactionalAndKeepsDeletion() {
        val path = folder.root.toPath().resolve("diary.db")
        val store = DiaryStore(path)
        val task = TaskEntity.create(date, "Задача", TaskCategory.PERSONAL)
        DriverManager.getConnection("jdbc:sqlite:$path").use { database ->
            database.createStatement().use { sql ->
                store.save(task)
                sql.executeQuery("SELECT count(*) FROM sync_task_changes").use { assertTrue(it.next()); assertEquals(0, it.getInt(1)) }
                sql.execute("INSERT INTO sync_journal_state VALUES(1,1)")
                store.save(task.copy(title = "Изменено"))
                val before = sql.executeQuery("SELECT sequence FROM sync_task_changes").use { assertTrue(it.next()); it.getLong(1) }
                assertFails { store.save(task.copy(title = "Откат"), AttachmentChanges(rename = mapOf("missing" to "file.txt"))) }
                sql.executeQuery("SELECT sequence, deleted FROM sync_task_changes").use {
                    assertTrue(it.next()); assertEquals(before, it.getLong(1)); assertEquals(0, it.getInt(2))
                }
                store.delete(task)
                sql.executeQuery("SELECT sequence, taskId, deleted FROM sync_task_changes").use {
                    assertTrue(it.next()); assertTrue(it.getLong(1) > before); assertEquals(task.id, it.getString(2)); assertEquals(1, it.getInt(3))
                    assertTrue(!it.next())
                }
            }
        }
    }
}
