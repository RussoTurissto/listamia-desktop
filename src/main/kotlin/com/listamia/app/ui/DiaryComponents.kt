package com.listamia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.cos
import kotlin.math.sin

internal val LocalDiaryDialogSize = staticCompositionLocalOf { DpSize(800.dp,600.dp) }

internal fun dialogBounds(window:DpSize):DpSize =
    DpSize((window.width-32.dp).coerceIn(200.dp,420.dp),
        (window.height-32.dp).coerceIn(160.dp,600.dp))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiaryDialog(
    onDismissRequest:()->Unit,
    confirmButton:@Composable ()->Unit,
    title:(@Composable ()->Unit)?=null,
    text:(@Composable ()->Unit)?=null,
    dismissButton:(@Composable ()->Unit)?=null,
    extraButton:(@Composable ()->Unit)?=null,
    stackActions:Boolean=false,
    hideActions:Boolean=false
) {
    val bounds=dialogBounds(LocalDiaryDialogSize.current)
    BasicAlertDialog(onDismissRequest=onDismissRequest,modifier=Modifier.width(bounds.width)) {
        Surface(modifier=Modifier.fillMaxWidth().heightIn(max=bounds.height).testTag("diary-dialog"),
            shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surface,
            contentColor=MaterialTheme.colorScheme.onSurface,tonalElevation=2.dp) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(title!=null) ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() }
                if(text!=null) {
                    Column(Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
                    }
                }
                if (!hideActions) {
                if(stackActions || extraButton!=null || bounds.width<290.dp) {
                    Box(Modifier.fillMaxWidth().heightIn(min=36.dp),propagateMinConstraints=true) { confirmButton() }
                    if(dismissButton!=null) Box(Modifier.fillMaxWidth().heightIn(min=36.dp),propagateMinConstraints=true) { dismissButton() }
                    if(extraButton!=null) Box(Modifier.fillMaxWidth().heightIn(min=36.dp),propagateMinConstraints=true) { extraButton() }
                } else {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        if(dismissButton!=null) Box(Modifier.weight(1f).heightIn(min=36.dp),propagateMinConstraints=true) { dismissButton() }
                        Box(Modifier.weight(1f).heightIn(min=36.dp),propagateMinConstraints=true) { confirmButton() }
                    }
                }
                }
            }
        }
    }
}

@Composable
internal fun <T> DiaryDropdown(selected:T,options:List<T>,label:(T)->String,onSelect:(T)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    var anchorWidth by remember { mutableStateOf(0) }
    val density=LocalDensity.current
    val menuWidth=with(density){anchorWidth.toDp()}.coerceAtLeast(1.dp)
    val menuHeight=(LocalDiaryDialogSize.current.height-120.dp).coerceIn(80.dp,280.dp)
    val arrowColor=MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick={expanded=!expanded},enabled=options.isNotEmpty(),
            modifier=Modifier.fillMaxWidth().testTag("diary-dropdown").onSizeChanged { anchorWidth=it.width }
                .semantics { stateDescription=if(expanded)"Развёрнут" else "Свёрнут" },
            shape=RoundedCornerShape(10.dp),
            contentPadding=PaddingValues(horizontal=12.dp,vertical=6.dp)) {
            Text(label(selected),Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
            Canvas(Modifier.padding(start=8.dp).size(16.dp)) {
                val stroke=1.6.dp.toPx()
                val a=if(expanded).64f else .36f
                val b=if(expanded).36f else .64f
                drawLine(arrowColor,Offset(size.width*.22f,size.height*a),Offset(size.width*.5f,size.height*b),stroke,StrokeCap.Round)
                drawLine(arrowColor,Offset(size.width*.5f,size.height*b),Offset(size.width*.78f,size.height*a),stroke,StrokeCap.Round)
            }
        }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false},
            modifier=Modifier.width(menuWidth).heightIn(max=menuHeight).testTag("diary-dropdown-menu")) {
            options.forEach { item ->
                DropdownMenuItem(text={Text(label(item),style=MaterialTheme.typography.bodyMedium)},
                    trailingIcon={ if(item==selected) Text("✓",color=MaterialTheme.colorScheme.primary) },
                    onClick={expanded=false;onSelect(item)},
                    contentPadding=PaddingValues(horizontal=12.dp,vertical=0.dp),
                    modifier=Modifier.semantics { stateDescription=if(item==selected)"Выбрано" else "Не выбрано" })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SettingsGear(enabled:Boolean,onClick:()->Unit,modifier:Modifier=Modifier) {
    val color=MaterialTheme.colorScheme.primary.let { if(enabled)it else it.copy(alpha=.38f) }
    TooltipArea(tooltip={Surface(shape=RoundedCornerShape(8.dp),shadowElevation=4.dp){
        Text("Настройки",Modifier.padding(horizontal=10.dp,vertical=6.dp),style=MaterialTheme.typography.bodySmall)
    }},modifier=modifier,delayMillis=500) {
        IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.size(44.dp).semantics{contentDescription="Настройки"}) {
            Canvas(Modifier.size(24.dp)) {
                val r=size.minDimension/2
                val stroke=1.9.dp.toPx()
                for(i in 0 until 8) {
                    val angle=i*Math.PI/4
                    val v=Offset(cos(angle).toFloat(),sin(angle).toFloat())
                    drawLine(color,center+v*(r*.69f),center+v*(r*.91f),stroke,StrokeCap.Round)
                }
                drawCircle(color,r*.68f,style=Stroke(stroke))
                drawCircle(color,r*.28f,style=Stroke(stroke))
            }
        }
    }
}
