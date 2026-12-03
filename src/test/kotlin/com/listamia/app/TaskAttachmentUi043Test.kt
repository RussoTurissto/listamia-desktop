package com.listamia.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.listamia.app.ui.PaperclipAction
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

class TaskAttachmentUi043Test {
    @get:Rule val rule=createComposeRule()
    @Test fun paperclipIsAccessibleAndClickableInBothThemes() {
        var dark by mutableStateOf(false)
        var opened by mutableStateOf(0)
        rule.setContent {
            MaterialTheme(colorScheme=if(dark) darkColorScheme() else lightColorScheme()) {
                Column {
                    PaperclipAction(3,28.dp){opened++;dark=true}
                    Text("Открыто: $opened")
                }
            }
        }
        rule.onNodeWithTag("task-paperclip").assertIsDisplayed()
        rule.onNodeWithContentDescription("Вложений: 3").assertHasClickAction().performClick()
        rule.onNodeWithText("Открыто: 1").assertIsDisplayed()
        rule.onNodeWithTag("task-paperclip").performClick()
        rule.runOnIdle{assertEquals(2,opened)}
    }
}
