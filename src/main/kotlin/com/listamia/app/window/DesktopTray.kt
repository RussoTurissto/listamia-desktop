package com.listamia.app.window

import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import javax.imageio.ImageIO

internal class DesktopTray private constructor(private val icon: TrayIcon) : AutoCloseable {
    fun notify(titles: List<String>) {
        icon.displayMessage("Листамия · Напоминания", titles.joinToString("\n").take(240), TrayIcon.MessageType.INFO)
    }

    override fun close() = SystemTray.getSystemTray().remove(icon)

    companion object {
        fun install(restore: () -> Unit, quit: () -> Unit): DesktopTray? {
            if (!SystemTray.isSupported()) return null
            val menu = PopupMenu().apply {
                add(MenuItem("Открыть Листамию").apply { addActionListener { restore() } })
                addSeparator()
                add(MenuItem("Выйти").apply { addActionListener { quit() } })
            }
            val image = ImageIO.read(DesktopTray::class.java.getResource("/brand/listamia.png"))
            val icon = TrayIcon(image, "Листамия", menu).apply {
                isImageAutoSize = true
                // Windows delivers both balloon clicks and tray activation here.
                addActionListener { restore() }
            }
            return try {
                SystemTray.getSystemTray().add(icon)
                DesktopTray(icon)
            } catch (_: java.awt.AWTException) { null }
        }
    }
}
