package com.listamia.app
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.listamia.app.ui.dialogBounds
import kotlin.test.*
class DiaryDialogTest {
    @Test fun dialogsFitWindowAtCommonLogicalSizes() {
        for(window in listOf(DpSize(320.dp,240.dp),DpSize(500.dp,400.dp),DpSize(1000.dp,700.dp),DpSize(1920.dp,1080.dp))) {
            val bounds=dialogBounds(window)
            assertTrue(bounds.width<=window.width-32.dp)
            assertTrue(bounds.height<=window.height-32.dp)
            assertTrue(bounds.width<=420.dp)
        }
    }
}
