package com.listamia.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.listamia.app.data.DiaryCategory
import com.listamia.app.data.DiaryStore
import org.jetbrains.skia.Image as SkiaImage
import java.util.UUID
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg

internal enum class DiaryHeader(val label:String) {
    NONE("Без фотографии"), MOUNTAINS("Горы"), LAKE("Озеро"), LAVENDER("Лаванда"),
    SAKURA("Сакура"), COAST("Побережье"), STARS("Звёзды"), AUTUMN("Осень"),
    LIBRARY("Библиотека"), JAPANESE("Японский сад"), GOLD("Золотой интерьер")
}

internal enum class HeaderHeight(val label:String, val transition:Int) {
    COMPACT("Компактная",42), STANDARD("Стандартная",78), LARGE("Высокая",126)
}

@Composable
internal fun HeaderArtwork(header: DiaryHeader, paper: Color, modifier: Modifier) {
    val bitmap = remember(header) {
        val resource = DiaryHeader::class.java.getResourceAsStream("/diary_headers/" + header.name.lowercase(java.util.Locale.ROOT) + ".webp")
        resource?.use { SkiaImage.makeFromEncoded(it.readBytes()).use { image -> image.toComposeImageBitmap() } }
    }
    Box(modifier) {
        if (bitmap != null) Image(bitmap, null, Modifier.matchParentSize(), contentScale=ContentScale.Crop)
        Spacer(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha=.58f), .55f to Color.Black.copy(alpha=.48f), 1f to paper)))
    }
}

@Composable
internal fun HeaderSettings(a: Appearance, onChange:(Appearance)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick={expanded=true}) { Text(a.header.label) }
        DropdownMenu(expanded,{expanded=false}) {
            DiaryHeader.entries.forEach { header -> DropdownMenuItem({Text(header.label)}, {
                onChange(a.copy(header=header)); expanded=false
            }) }
        }
    }
    if (a.header != DiaryHeader.NONE) {
        HeaderArtwork(a.header, Color(if(a.dark)a.paper.dark else a.paper.light), Modifier.fillMaxWidth().height(80.dp))
        HeaderHeight.entries.forEach { h ->
            Row(Modifier.clickable { onChange(a.copy(headerHeight=h)) }, verticalAlignment=Alignment.CenterVertically) {
                RadioButton(a.headerHeight==h, null)
                Text(h.label, Modifier.padding(8.dp))
            }
        }
    }
}

@Composable
internal fun CategorySettings(store: DiaryStore, categories: List<DiaryCategory>, onChange:()->Unit) {
    var editing by remember { mutableStateOf<DiaryCategory?>(null) }
    var removing by remember { mutableStateOf<DiaryCategory?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun applyChange(action:()->Unit) {
        try {
            action()
            onChange()
            editing=null
            removing=null
            error=null
        } catch(e:Exception) { error=e.message ?: "Не удалось изменить категорию" }
    }
    categories.forEach { category ->
        OutlinedButton(onClick={error=null; editing=category}, modifier=Modifier.fillMaxWidth()) { Text(category.title) }
    }
    Button(onClick={error=null; editing=DiaryCategory(UUID.randomUUID().toString(),"",null)}) { Text("Добавить категорию") }
    editing?.let { category ->
        var title by remember(category) { mutableStateOf(category.title) }
        var hex by remember(category) { mutableStateOf(category.color?.let { "%06X".format(it and 0xffffff) }.orEmpty()) }
        AlertDialog(onDismissRequest={editing=null}, title={Text("Категория")}, text={Column {
            OutlinedTextField(title,{title=it.take(40)},readOnly=category.builtIn,label={Text("Название")},singleLine=true)
            OutlinedTextField(hex,{hex=it.removePrefix("#").take(6)},label={Text("Цвет HEX")},singleLine=true)
            if (!category.builtIn && category in categories) TextButton(onClick={removing=category; editing=null}) { Text("Удалить категорию") }
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }},confirmButton={TextButton(enabled=title.isNotBlank() && (hex.isEmpty() || parseHeadingHex(hex)!=null),
            onClick={applyChange { store.saveCategory(category.copy(title=title.trim(),color=parseHeadingHex(hex))) }}) { Text("Сохранить") }},
            dismissButton={TextButton(onClick={editing=null}) { Text("Отмена") }})
    }
    removing?.let { category ->
        val count=remember(category) { store.tasks().count { it.customCategoryId==category.id } }
        var target by remember(category) { mutableStateOf(categories.first { it.id=="PERSONAL" }) }
        var expanded by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest={removing=null}, title={Text("Удалить «" + category.title + "»?")}, text={Column {
            Text("Связанных задач: " + count + ". Перенести в категорию")
            Box {
                OutlinedButton(onClick={expanded=true}) { Text(target.title) }
                DropdownMenu(expanded,{expanded=false}) { categories.filter { it.id!=category.id }.forEach { item ->
                    DropdownMenuItem({Text(item.title)},{target=item;expanded=false})
                } }
            }
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }}, confirmButton={TextButton(onClick={applyChange { store.removeCategory(category.id,target) }}) { Text("Удалить") }},
            dismissButton={TextButton(onClick={removing=null}) { Text("Отмена") }})
    }
}

private object StartupRegistration {
    const val key = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    fun command():String? = if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER,key,"Listamia"))
        Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER,key,"Listamia") else null

    fun update(enabled:Boolean, tray:Boolean) {
        if (enabled) {
            val exe=ProcessHandle.current().info().command().orElseThrow()
            require(java.nio.file.Path.of(exe).fileName.toString().equals("Listamia.exe",true)) { "Автозапуск доступен после установки Листамии" }
            Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER,key)
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER,key,"Listamia", "\"" + exe + "\" --startup" + if(tray)" --tray" else "")
        } else if(command()!=null) Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER,key,"Listamia")
    }
}

@Composable
internal fun StartupSettings() {
    val initial=remember { runCatching { StartupRegistration.command() } }
    var enabled by remember { mutableStateOf(initial.getOrNull()!=null) }
    var tray by remember { mutableStateOf(initial.getOrNull()?.endsWith(" --tray")==true) }
    var error by remember { mutableStateOf(initial.exceptionOrNull()?.localizedMessage) }
    fun update(next:Boolean, hidden:Boolean) {
        try {
            StartupRegistration.update(next,hidden)
            enabled=next; tray=hidden; error=null
        } catch(e:Exception) { error=e.localizedMessage }
    }
    Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(enabled,{update(it,tray)});Text("Запускать вместе с Windows") }
    Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(tray,{update(enabled,it)},enabled=enabled);Text("Запускать в системный трей") }
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
}
