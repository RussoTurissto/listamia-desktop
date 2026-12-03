package com.listamia.app

import com.listamia.app.sync.LanTaskEdit
import com.listamia.app.sync.LanTaskStore
import java.io.IOException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanTaskStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun retryAfterRestartAcknowledgesWithoutChangingRevision() {
        val path = folder.root.toPath().resolve("task.json")
        val store = LanTaskStore(path)
        val id = store.snapshot().storeId
        val android = LanTaskEdit(id, UUID.randomUUID().toString(), 0, "Правка Android")
        assertEquals(1L, store.apply(android).task.revision)
        val windows = LanTaskEdit(id, UUID.randomUUID().toString(), 1, "Правка Windows")
        assertEquals(2L, store.apply(windows).task.revision)

        val reopened = LanTaskStore(path)
        assertEquals(reopened.snapshot(), reopened.apply(android).task)
        assertEquals(2L, reopened.snapshot().revision)
        assertEquals("Правка Windows", reopened.snapshot().title)
        assertFailsWith<IOException> { reopened.apply(android.copy(title = "Другая правка")) }
    }

    @Test fun differentProfileOrOldRevisionCannotOverwriteCurrentTask() {
        val store = LanTaskStore(folder.root.toPath().resolve("task.json"))
        val id = store.snapshot().storeId
        val first = LanTaskEdit(id, UUID.randomUUID().toString(), 0, "Версия ПК")
        val current = store.apply(first).task
        val stale = LanTaskEdit(id, UUID.randomUUID().toString(), 0, "Версия телефона")
        val foreign = LanTaskEdit(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 1, "Чужой профиль")
        assertTrue(store.apply(stale).conflict)
        assertTrue(store.apply(foreign).conflict)
        assertEquals(current, store.snapshot())
    }
}
