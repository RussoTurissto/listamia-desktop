package com.listamia.app.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.formdev.flatlaf.FlatClientProperties
import com.formdev.flatlaf.FlatLightLaf
import java.awt.Color
import java.awt.Font
import javax.swing.JFrame
import javax.swing.UIManager

internal fun installWindowChrome() {
    com.formdev.flatlaf.FlatLaf.setUseNativeWindowDecorations(true)
    FlatLightLaf.setup()
    val resource = WindowGeometry::class.java.getResourceAsStream("/fonts/caveat.ttf")
    resource?.use {
        UIManager.put("TitlePane.font", Font.createFont(Font.TRUETYPE_FONT, it).deriveFont(Font.BOLD, 26f))
    }
    UIManager.put("TitlePane.centerTitle", false)
    UIManager.put("TitlePane.buttonSize", java.awt.Dimension(44, 38))
}

@Composable
internal fun WindowChrome(frame: JFrame, dark: Boolean) {
    DisposableEffect(frame, dark) {
        if (UIManager.getLookAndFeel() !is FlatLightLaf) {
            installWindowChrome()
            javax.swing.SwingUtilities.updateComponentTreeUI(frame)
        }
        frame.rootPane.apply {
            putClientProperty(FlatClientProperties.TITLE_BAR_HEIGHT, 38)
            putClientProperty(FlatClientProperties.TITLE_BAR_SHOW_ICON, false)
            putClientProperty(FlatClientProperties.TITLE_BAR_BACKGROUND, Color(if (dark) 0x303831 else 0x536C48))
            putClientProperty(FlatClientProperties.TITLE_BAR_FOREGROUND, Color.WHITE)
        }
        onDispose { }
    }
}
