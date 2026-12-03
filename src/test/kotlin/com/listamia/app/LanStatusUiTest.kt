package com.listamia.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.listamia.app.ui.*
import org.junit.Rule
import org.junit.Test

class LanStatusUiTest {
    @get:Rule val rule = createComposeRule()
    @Test fun connectionCardAndActionsInBothThemes() {
        var running by mutableStateOf(false)
        var dark by mutableStateOf(false)
        rule.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Column(Modifier.width(360.dp)) {
                    LanStatusCard("Телефон не подключён", if (running) "ПК готов к сопряжению" else "Обмен данными остановлен",
                        "Все изменения сохраняются локально", false)
                    SyncMenuAction("Запустить обмен", "refresh", filled = true, chevron = false) { running = true }
                    SyncMenuAction("Подключить телефон", "qr", enabled = running) { dark = true }
                    SyncMenuAction("Отключить телефон", "close", enabled = false) {}
                }
            }
        }
        rule.onNodeWithTag("lan-status").assertIsDisplayed()
        rule.onNodeWithText("Подключить телефон").assertIsNotEnabled()
        rule.onNodeWithText("Запустить обмен").performClick()
        rule.onNodeWithText("ПК готов к сопряжению").assertIsDisplayed()
        rule.onNodeWithText("Подключить телефон").assertIsEnabled().performClick()
        rule.onNodeWithTag("lan-status").assertIsDisplayed()
        rule.onNodeWithText("Отключить телефон").assertIsNotEnabled()
    }
}
