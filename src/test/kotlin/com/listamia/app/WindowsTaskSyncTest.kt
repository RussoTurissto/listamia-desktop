package com.listamia.app

import com.listamia.app.data.AttachmentChanges
import com.listamia.app.data.AttachmentPacket
import com.listamia.app.data.AttachmentRename
import com.listamia.app.data.CatalogCategory
import com.listamia.app.data.CatalogEdit
import com.listamia.app.data.DiaryBackup
import com.listamia.app.data.DiaryStore
import com.listamia.app.data.DailyNoteEntity
import com.listamia.app.data.NoteEdit
import com.listamia.app.data.TaskCategory
import com.listamia.app.data.TaskEntity
import com.listamia.app.data.TaskSyncEdit
import com.listamia.app.data.SharedAttachment
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WindowsTaskSyncTest {
    @get:Rule val folder = TemporaryFolder()
    private val date = LocalDate.of(2026, 12, 3)

    @Test fun categoriesApplyAtomicallyAndAllowPortableCustomTasks() {
        val store = DiaryStore(folder.root.toPath().resolve("diary.db"))
        val epoch = store.taskSync.enable()
        val original = store.taskSync.pullCatalog().categories
        val custom = CatalogCategory(UUID.randomUUID().toString(), "Проекты", null, "list", 2, false)
        val accepted = store.taskSync.pushCatalog(CatalogEdit(epoch, original, original + custom))
        assertTrue(accepted.accepted)
        assertTrue(!store.taskSync.pushCatalog(CatalogEdit(epoch, original, original + custom.copy(title = "Старые проекты"))).accepted)
        val task = TaskEntity.create(date, "С категорией", TaskCategory.PERSONAL).copy(customCategoryId = custom.id)
        assertNotNull(store.taskSync.push(epoch, TaskSyncEdit("category-test", task.id, 0, task)).revision)
        assertEquals(custom.id, store.tasks().single().customCategoryId)
    }

    @Test fun attachmentsKeepOriginalBytesAndCannotBeRecreatedAfterLocalRemoval() {
        val store = DiaryStore(folder.root.toPath().resolve("diary.db"))
        val epoch = store.taskSync.enable()
        val day = date.toEpochDay()
        val content = "Оригинальное вложение".encodeToByteArray()
        val id = UUID.randomUUID().toString()
        val metadata = SharedAttachment(id, "day:$day", "Звук.wav", "audio/wav", content.size.toLong(), 1)
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))
        val packet = AttachmentPacket(metadata, sha)
        assertFails { store.taskSync.writeAttachment(epoch, packet.copy(sha256 = "wrong"), content) }
        assertEquals("stored", store.taskSync.writeAttachment(epoch, packet, content).status)
        assertEquals("known", store.taskSync.writeAttachment(epoch, packet, content).status)
        assertEquals(listOf(metadata), store.taskSync.listAttachments(epoch, "").entries)
        assertTrue(content.contentEquals(assertNotNull(store.taskSync.readAttachment(epoch, id)).second))
        val rename = AttachmentRename(id, metadata.name, "Новая запись.wav")
        assertEquals("renamed", store.taskSync.renameAttachment(epoch, rename).status)
        assertEquals("known", store.taskSync.renameAttachment(epoch, rename).status)
        assertEquals("conflict", store.taskSync.renameAttachment(epoch, rename.copy(next = "Другая запись.wav")).status)
        val updated = assertNotNull(store.taskSync.readAttachment(epoch, id))
        assertEquals(rename.next, updated.first.metadata.name)
        assertTrue(content.contentEquals(updated.second))
        assertTrue(store.taskSync.attachmentDeletions(epoch, listOf(id)).retired.isEmpty())
        assertEquals("profile", store.taskSync.deleteReviewedAttachment("old-epoch", updated.first.metadata).status)
        assertEquals("conflict", store.taskSync.deleteReviewedAttachment(epoch, metadata).status)
        assertNotNull(store.taskSync.readAttachment(epoch, id))
        assertEquals("deleted", store.taskSync.deleteReviewedAttachment(epoch, updated.first.metadata).status)
        assertEquals("deleted", store.taskSync.deleteReviewedAttachment(epoch, updated.first.metadata).status)
        assertEquals(listOf(id), store.taskSync.attachmentDeletions(epoch, listOf(id)).retired)
        assertEquals("missing", store.taskSync.renameAttachment(epoch, rename).status)
        assertEquals("retired", store.taskSync.writeAttachment(epoch, packet, content).status)
        assertNull(store.taskSync.readAttachment(epoch, id))
    }

    @Test fun noteRevisionIsRetriedWithoutResurrectingADeletedNote() {
        val path = folder.root.toPath().resolve("diary.db")
        val day = date.toEpochDay()
        val store = DiaryStore(path)
        store.saveNote(DailyNoteEntity(day, "На ПК", 1))
        val epoch = store.taskSync.enable()
        val seeded = store.taskSync.pullNotes(0).changes.single()
        assertEquals("На ПК", seeded.content)
        val edit = NoteEdit(day, seeded.revision, "На телефоне")
        store.taskSync.editingNoteDay = day
        assertTrue(store.taskSync.pushNote(epoch, edit).busy)
        store.taskSync.editingNoteDay = null
        val accepted = assertNotNull(store.taskSync.pushNote(epoch, edit).accepted)
        assertFails { store.saveNote(DailyNoteEntity(day, "Старый редактор", 3), expectedContent = "На ПК") }
        assertFails { store.deleteNote(day, expectedContent = "На ПК") }
        val reopened = DiaryStore(path)
        assertEquals(accepted, reopened.taskSync.pushNote(epoch, edit).accepted)
        assertEquals(listOf(accepted), reopened.taskSync.pullNotes(seeded.revision).changes)
        reopened.deleteNote(day)
        val deleted = assertNotNull(reopened.taskSync.pushNote(epoch, edit).conflict)
        assertTrue(deleted.revision > accepted.revision)
        assertNull(deleted.content)
        assertNull(reopened.note(day))
    }

    @Test fun noteDeletionCannotRemoveFilesAndRestoreFencesOldNoteEdits() {
        val directory = folder.root.toPath()
        val day = date.toEpochDay()
        val store = DiaryStore(directory.resolve("diary.db"))
        val attachment = AttachmentChanges.stage(Files.writeString(directory.resolve("note.txt"), "Файл"), directory)
        store.saveNote(DailyNoteEntity(day, "Исходная заметка", 1), AttachmentChanges(add = listOf(attachment)))
        val archive = directory.resolve("copy.zip")
        store.writeBackup(archive)
        val epoch = store.taskSync.enable()
        val seeded = store.taskSync.pullNotes(0).changes.single()
        assertTrue(assertNotNull(store.taskSync.pushNote(epoch, NoteEdit(day, seeded.revision, null)).conflict).hasAttachments)
        val edit = NoteEdit(day, seeded.revision, "Изменённый текст")
        assertNotNull(store.taskSync.pushNote(epoch, edit).accepted)
        assertEquals(attachment.id, store.attachments("note:$day").single().id)
        DiaryBackup.open(archive).use { store.restoreBackup(it) }
        assertEquals("", store.taskSync.pushNote(epoch, edit).epoch)
        val newEpoch = store.taskSync.enable()
        assertTrue(newEpoch != epoch)
        assertNull(store.taskSync.pushNote(epoch, edit).accepted)
        assertEquals("Исходная заметка", store.taskSync.pullNotes(0).changes.single().content)
    }

    @Test fun upgradeSeedsNotesForPreviouslyEnabledSyncProfile() {
        val path = folder.root.toPath().resolve("diary.db")
        val store = DiaryStore(path)
        val day = date.toEpochDay()
        val epoch = store.taskSync.enable()
        store.saveNote(DailyNoteEntity(day, "Заметка старого профиля", 1))
        java.sql.DriverManager.getConnection("jdbc:sqlite:$path").use { db ->
            db.createStatement().use { sql ->
                listOf("INSERT", "UPDATE", "DELETE").forEach { sql.execute("DROP TRIGGER sync_notes_$it") }
                sql.execute("DROP TABLE sync_note_changes")
                sql.execute("PRAGMA user_version=5")
            }
        }
        val upgraded = DiaryStore(path)
        val seeded = upgraded.taskSync.pullNotes(0)
        assertEquals(epoch, seeded.epoch)
        assertEquals("Заметка старого профиля", seeded.changes.single().content)
    }

    @Test fun seedPushAndRetrySurviveRestartAndDoNotResurrectDeletedTask() {
        val path = folder.root.toPath().resolve("diary.db")
        val store = DiaryStore(path)
        val task = TaskEntity.create(date, "На ПК", TaskCategory.WORK)
        store.save(task)
        assertTrue(store.taskSync.pull(0).changes.isEmpty())
        val epoch = store.taskSync.enable()
        val seed = store.taskSync.pull(0).changes.single()
        val edit = TaskSyncEdit("phone:1", task.id, seed.revision, task.copy(title = "На телефоне"))
        val accepted = assertNotNull(store.taskSync.push(epoch, edit).revision)
        val reopened = DiaryStore(path)
        assertEquals(accepted, reopened.taskSync.push(epoch, edit).revision)
        assertEquals(listOf(accepted), reopened.taskSync.pull(seed.revision).changes.map { it.revision })
        assertEquals("На телефоне", reopened.tasks().single().title)
        assertFails { reopened.save(task.copy(title = "Старый редактор"), expected = task) }
        reopened.delete(reopened.tasks().single())
        val stale = reopened.taskSync.push(epoch, edit.copy(operation = "phone:2", base = accepted))
        assertNull(stale.revision)
        val tombstone = assertNotNull(stale.conflict)
        assertNull(tombstone.task)
        assertTrue(tombstone.revision > accepted)
        assertTrue(reopened.tasks().isEmpty())
    }

    @Test fun attachmentAndBackupRestoreCannotBeOverwrittenByPhone() {
        val directory = folder.root.toPath()
        val store = DiaryStore(directory.resolve("diary.db"))
        val file = Files.write(directory.resolve("a.txt"), byteArrayOf(1, 2))
        val task = TaskEntity.create(date, "Задача с файлом", TaskCategory.WORK)
        val item = AttachmentChanges.stage(file, directory)
        store.save(task, AttachmentChanges(add = listOf(item)))
        val archive = directory.resolve("copy.zip")
        store.writeBackup(archive)
        val epoch = store.taskSync.enable()
        val change = store.taskSync.pull(0).changes.single()
        assertTrue(!change.blocked)
        val edit = TaskSyncEdit("phone:1", task.id, change.revision, null)
        assertTrue(assertNotNull(store.taskSync.push(epoch, edit).conflict).blocked)
        assertEquals(item.id, store.attachments("task:${task.id}").single().id)
        DiaryBackup.open(archive).use { store.restoreBackup(it) }
        assertEquals("", store.taskSync.push(epoch, edit).epoch)
        assertTrue(store.taskSync.enable() != epoch)
        assertEquals(task, store.tasks().single())
    }

    @Test fun aResolutionUsesTheReviewedVersionAndItsRetryDoesNotWriteAgain() {
        val store = DiaryStore(folder.root.toPath().resolve("diary.db"))
        val task = TaskEntity.create(date, "Исходная", TaskCategory.WORK)
        val epoch = store.taskSync.enable()
        store.save(task)
        val old = store.taskSync.lookup(task.id).changes.single()
        store.save(task.copy(title = "Новая версия ПК"))
        val draft = task.copy(title = "Версия телефона")
        val refused = assertNotNull(store.taskSync.push(epoch, TaskSyncEdit("resolve:old", task.id, old.revision, draft)).conflict)
        assertEquals("Новая версия ПК", refused.task?.title)
        assertEquals(refused, store.taskSync.lookup(task.id).changes.single())
        val current = TaskSyncEdit("resolve:current", task.id, refused.revision, draft)
        val accepted = assertNotNull(store.taskSync.push(epoch, current).revision)
        assertEquals(accepted, store.taskSync.push(epoch, current).revision)
        assertEquals("Версия телефона", store.tasks().single().title)
        assertEquals(accepted, store.taskSync.lookup(task.id).changes.single().revision)
    }
}
