package com.listamia.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.*
import com.listamia.app.ui.*
import org.junit.Rule
import org.junit.Test

class DiaryControlsUiTest {
    @get:Rule val rule=createComposeRule()
    @Test fun dropdownStartsClosedSelectsAndClosesInBothThemes() {
        rule.setContent {
            var dark by remember { mutableStateOf(false) }
            var selection by remember { mutableStateOf("Без фотографии") }
            MaterialTheme(colorScheme=if(dark) darkColorScheme() else lightColorScheme()) {
                Column(Modifier.width(320.dp)) {
                    TextButton(onClick={dark=!dark}) { Text("Сменить тему") }
                    DiaryDropdown(selection,listOf("Без фотографии","Горы","Библиотека"),{it}) { selection=it }
                }
            }
        }
        rule.onNodeWithTag("diary-dropdown-menu").assertDoesNotExist()
        rule.onNodeWithTag("diary-dropdown").performClick()
        rule.onNodeWithText("Библиотека").performClick()
        rule.onNodeWithTag("diary-dropdown-menu").assertDoesNotExist()
        rule.onNodeWithText("Библиотека").assertIsDisplayed()
        rule.onNodeWithText("Сменить тему").performClick()
        rule.onNodeWithTag("diary-dropdown").performClick()
        rule.onNodeWithText("Горы").performClick()
        rule.onNodeWithTag("diary-dropdown-menu").assertDoesNotExist()
        rule.onNodeWithText("Горы").assertIsDisplayed()
    }
    @Test fun gearOpensAndClosesCompactDialog() {
        rule.setContent {
            var show by remember{mutableStateOf(false)}
            MaterialTheme {
                CompositionLocalProvider(LocalDiaryDialogSize provides DpSize(400.dp,320.dp)) {
                    SettingsGear(true,{show=true})
                    if(show) DiaryDialog(onDismissRequest={show=false},title={Text("Верхняя заставка")},
                        text={Text("Без фотографии")},confirmButton={TextButton(onClick={show=false}){Text("Назад")}})
                }
            }
        }
        rule.onNodeWithContentDescription("Настройки").performClick()
        rule.onNodeWithTag("diary-dialog").assertExists()
        rule.onNodeWithText("Назад").performClick()
        rule.onNodeWithTag("diary-dialog").assertDoesNotExist()
    }
}
