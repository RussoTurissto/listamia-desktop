package com.listamia.app

import com.listamia.app.data.*
import com.listamia.app.ui.*
import org.jetbrains.skia.Image
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import java.util.UUID
import kotlin.test.*

class Stable023Test {
    @Test fun upgradeAndCategoryTransferPreserveDiary() {
        val dir=Files.createTempDirectory("listamia-schema2")
        try {
            val path=dir.resolve("diary.db")
            val original=DiaryStore(path)
            val task=TaskEntity.create(LocalDate.now(),"План",TaskCategory.WORK)
            original.save(task)
            original.setPreference("appearance.v1","GRID|BLUE|true|false|true|true")
            DriverManager.getConnection("jdbc:sqlite:"+path).use { c -> c.createStatement().use { sql ->
                sql.execute("DROP TABLE task_categories")
                sql.execute("PRAGMA user_version=2")
            } }
            val store=DiaryStore(path)
            assertEquals(task,store.tasks().single())
            assertEquals(DiaryHeader.NONE,Appearance.read(store).header)
            assertEquals(Paper.GRID,Appearance.read(store).paper)
            val category=DiaryCategory(UUID.randomUUID().toString(),"Учёба",0xff314863.toInt())
            store.saveCategory(category)
            store.save(task.copy(customCategoryId=category.id))
            store.saveCategory(category.copy(title="Обучение"))
            assertFails { store.saveCategory(category.copy(id=UUID.randomUUID().toString(),title="обучение")) }
            assertFails { store.removeCategory(category.id,category.copy(id=UUID.randomUUID().toString())) }
            assertEquals(category.id,store.tasks().single().categoryKey())
            store.removeCategory(category.id,store.categories().first { it.id=="PERSONAL" })
            val after=DiaryStore(path).tasks().single()
            assertEquals(task.id,after.id)
            assertEquals(task.title,after.title)
            assertEquals("PERSONAL",after.categoryKey())
            assertNull(after.customCategoryId)
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun allHeaderAssetsAndPreferences() {
        for (header in DiaryHeader.entries.filterNot { it==DiaryHeader.NONE }) {
            val bytes=javaClass.getResourceAsStream("/diary_headers/"+header.name.lowercase(java.util.Locale.ROOT)+".webp")!!.use { it.readBytes() }
            Image.makeFromEncoded(bytes).use { assertEquals(1440,it.width); assertEquals(720,it.height) }
            for (height in HeaderHeight.entries) for (dark in listOf(false,true)) {
                val a=Appearance(header=header,headerHeight=height,dark=dark)
                assertEquals(a,Appearance.decode(a.encode()))
            }
        }
    }
}
