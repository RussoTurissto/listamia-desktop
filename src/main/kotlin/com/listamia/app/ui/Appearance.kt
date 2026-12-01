package com.listamia.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.listamia.app.data.DiaryStore
import com.listamia.app.domain.*
import kotlin.math.ceil
import kotlin.random.Random

internal val Handwriting = FontFamily(Font("fonts/caveat.ttf"))
internal enum class Paper(val label:String,val light:Long,val dark:Long) {
    LINED("Классическая в линейку",0xFFF9F1DE,0xFF32291F),
    VINTAGE("Винтажная",0xFFEFE1C0,0xFF3C2C22),
    MARGIN("Линейка с красным полем",0xFFF7F1E6,0xFF30292A),
    GRID("В клетку",0xFFF1F2E8,0xFF27312F),
    DOTS("В точку",0xFFF8F6EE,0xFF30312E),
    WATERCOLOR("Отрывной блокнот",0xFFF8F0DC,0xFF352E25),
    SPIRAL("На пружине",0xFFF8EEDC,0xFF342C24),
    BOTANICAL("Плотная бумага",0xFFF2F0EA,0xFF2D3031),
    PARCHMENT("Лист ежедневника",0xFFEAD7B3,0xFF423126),
    PLAIN("Кремовая без разметки",0xFFFBF3E3,0xFF292A2B)
}
internal enum class Ink(val label:String,val light:Long,val dark:Long) {
    DEFAULT("Обычные",0xFF403B32,0xFFE8E4D8),BLUE("Синие",0xFF234F83,0xFFB2D3FF),
    GREEN("Зелёные",0xFF28603A,0xFFB0E0B9),BURGUNDY("Бордовые",0xFF852B49,0xFFF5B2C7),
    VIOLET("Фиолетовые",0xFF65408C,0xFFD6BFFF)
}
internal data class Appearance(val paper:Paper=Paper.LINED,val ink:Ink=Ink.DEFAULT,
    val handwriting:Boolean=false,val headingHandwriting:Boolean=false,val texture:Boolean=true,val dark:Boolean=false) {
    fun encode()=listOf(paper.name,ink.name,handwriting,headingHandwriting,texture,dark).joinToString("|")
    companion object {
        fun decode(raw:String?,dark:Boolean=false):Appearance {
            val p=raw?.split('|') ?: return Appearance(dark=dark)
            if(p.size!=6)return Appearance(dark=dark)
            return runCatching { Appearance(Paper.valueOf(p[0]),Ink.valueOf(p[1]),p[2].toBooleanStrict(),p[3].toBooleanStrict(),p[4].toBooleanStrict(),p[5].toBooleanStrict()) }.getOrElse { Appearance(dark=dark) }
        }
        fun read(store:DiaryStore)=decode(store.preference("appearance.v1"),store.preference("theme")=="DARK")
    }
}
internal data class PaperGrid(val pitch:Int,val inset:Int,val row:Int)
internal val LocalAppearance=staticCompositionLocalOf { Appearance() }
internal val LocalGrid=staticCompositionLocalOf { PaperGrid(30,6,30) }
@Composable internal fun inkColor():Color { val a=LocalAppearance.current;return Color(if(a.dark)a.ink.dark else a.ink.light) }
@Composable internal fun bodyStyle(heading:Boolean=false,small:Boolean=false):TextStyle {
    val a=LocalAppearance.current;val hand=if(heading)a.headingHandwriting else a.handwriting
    return TextStyle(fontFamily=if(hand)Handwriting else if(heading)FontFamily.Serif else FontFamily.Default,
        fontWeight=if(heading)FontWeight.Bold else FontWeight.Normal,
        fontSize=if(heading){if(hand)24.sp else 19.sp}else if(small){if(hand)17.sp else 13.sp}else{if(hand)21.sp else 16.sp},
        color=inkColor())
}
@Composable internal fun paperGrid():PaperGrid {
    val a=LocalAppearance.current;val den=LocalDensity.current;val measure=rememberTextMeasurer()
    val styles=listOf(bodyStyle(),bodyStyle(true),bodyStyle(small=true))
    return remember(a.paper,den,measure,styles) {
        var ascent=0;var descent=0
        styles.forEach { val m=measure.measure("Приоритетные Уруру gjpq",style=it)
            ascent=maxOf(ascent,ceil(m.firstBaseline).toInt());descent=maxOf(descent,ceil(m.size.height-m.firstBaseline).toInt()) }
        val pad=with(den){2.dp.roundToPx().coerceAtLeast(1)}
        val cell=a.paper in setOf(Paper.GRID,Paper.DOTS)
        val natural=maxOf(with(den){26.dp.roundToPx()},ascent+descent+2*pad)
        val pitch=if(cell)with(den){8.dp.roundToPx().coerceAtLeast(1)}else natural
        val row=((natural+pitch-1)/pitch)*pitch
        PaperGrid(pitch,if(cell)0 else descent+pad,row)
    }
}
@Composable internal fun Modifier.sheet(scroll:ScrollState):Modifier {
    val a=LocalAppearance.current;val grid=LocalGrid.current
    val paper=Color(if(a.dark)a.paper.dark else a.paper.light);val ink=inkColor()
    val fibers = remember(a.paper,a.texture) {
        val random=Random(407+a.paper.ordinal)
        if(a.texture) Array(500){FloatArray(4){random.nextFloat()}} else emptyArray<FloatArray>()
    }
    // Cache the modifier across unrelated recompositions. Only size changes
    // rebuild the geometry; scrolling changes the phase in the draw pass.
    return then(remember(a,grid,scroll,paper,ink,fibers) { Modifier.drawWithCache {
        val w=size.width;val h=size.height
        val step=grid.pitch.toFloat().coerceAtLeast(1f)
        val left=24.dp.toPx();val right=w-8.dp.toPx()
        val fiberDx=5.dp.toPx();val fiberDy=.45.dp.toPx()
        val fiberWidth=.55.dp.toPx();val ruleWidth=.65.dp.toPx()
        // Batch hundreds of tiny fibers into sixteen paths with near-identical opacity.
        val fiberPaths=Array(16){Path()}
        fibers.forEach { f ->
            val x=f[0]*w;val y=f[1]*h
            fiberPaths[(f[2]*16).toInt().coerceIn(0,15)].apply {
                moveTo(x,y);lineTo(x+(f[3]-.5f)*fiberDx,y+fiberDy)
            }
        }
        val rule=ink.copy(alpha=.19f)
        val horizontal=Path();val vertical=Path()
        val dots=mutableListOf<Offset>()
        if(a.paper !in setOf(Paper.PLAIN,Paper.BOTANICAL)&&right>left){
            var y=0f
            while(y<h){
                if(a.paper==Paper.DOTS){var x=left;while(x<right){dots.add(Offset(x,y));x+=step}}
                else {horizontal.moveTo(left,y);horizontal.lineTo(right,y)}
                y+=step
            }
            if(a.paper==Paper.GRID){var x=left;while(x<right){vertical.moveTo(x,0f);vertical.lineTo(x,h);x+=step}}
        }
        val vintage=if(a.paper==Paper.VINTAGE)Brush.radialGradient(listOf(Color.Transparent,Color(0xFF806D55).copy(alpha=.17f)),radius=maxOf(w,h).coerceAtLeast(1f)*.65f) else null
        onDrawBehind {
            drawRect(paper)
            if(a.texture)fiberPaths.forEachIndexed{index,path->drawPath(path,ink.copy(alpha=.025f+.022f*(index+.5f)/16f),style=Stroke(fiberWidth))}
            vintage?.let { drawRect(it) }
            if(a.paper in setOf(Paper.MARGIN,Paper.PARCHMENT))drawLine(Color(0xFFBA6470).copy(alpha=.55f),Offset(18.dp.toPx(),0f),Offset(18.dp.toPx(),h),1.dp.toPx())
            if(a.paper==Paper.SPIRAL){var y=26.dp.toPx();while(y<h){drawCircle(ink.copy(alpha=.4f),4.dp.toPx(),Offset(8.dp.toPx(),y));drawOval(ink.copy(alpha=.5f),Offset(0f,y-4.dp.toPx()),Size(15.dp.toPx(),8.dp.toPx()),style=Stroke(2.dp.toPx()));y+=30.dp.toPx()}}
            if(a.paper==Paper.WATERCOLOR){var x=8.dp.toPx();while(x<w-8.dp.toPx()){drawCircle(ink.copy(alpha=.24f),.7.dp.toPx(),Offset(x,4.dp.toPx()));x+=4.dp.toPx()}}
            if(a.paper !in setOf(Paper.PLAIN,Paper.BOTANICAL)&&right>left){
                val phase=((step-grid.inset-scroll.value)%step+step)%step
                clipRect {
                    translate(top=phase) {
                        if(a.paper==Paper.DOTS)drawPoints(dots,PointMode.Points,rule,strokeWidth=ruleWidth*2,cap=StrokeCap.Round)
                        else drawPath(horizontal,rule,style=Stroke(ruleWidth))
                    }
                }
                if(a.paper==Paper.GRID)drawPath(vertical,rule,style=Stroke(ruleWidth))
            }
        }
    } })
}

@Composable internal fun alignedPaperInset(desired:Dp):Dp {
    val g=LocalGrid.current
    val p=LocalAppearance.current.paper
    if(p !in setOf(Paper.GRID,Paper.DOTS))return desired
    return with(LocalDensity.current){
        val left=24.dp.roundToPx();val delta=(desired.roundToPx()-left).coerceAtLeast(0)
        (left+((delta+g.pitch-1)/g.pitch)*g.pitch).toDp()
    }
}
internal fun alignedShift(baseline:Int,pitch:Int,inset:Int):Int {
    if(baseline<0||pitch<=0)return 0
    return (((baseline+inset+pitch-1)/pitch)*pitch-inset-baseline).coerceAtLeast(0)
}
@Composable internal fun Modifier.paperAligned(align:Boolean=true):Modifier {
    val g=LocalGrid.current
    return layout { m,c ->
        val p=m.measure(c.copy(minHeight=0));val first=p[FirstBaseline]
        val shift=if(align&&first!=AlignmentLine.Unspecified)alignedShift(first,g.pitch,g.inset)else 0
        val h=c.constrainHeight(((p.height+shift+g.pitch-1)/g.pitch)*g.pitch)
        val y=shift.coerceAtMost((h-p.height).coerceAtLeast(0))
        val lines=mutableMapOf<AlignmentLine,Int>();if(first!=AlignmentLine.Unspecified)lines[FirstBaseline]=first+y
        layout(p.width,h,lines){p.placeRelative(0,y)}
    }
}
internal fun annotated(value:String,highlight:Color=Color(0xFFDBC36A)):AnnotatedString {
    val doc=RichText.decode(value)
    return buildAnnotatedString {
        append(doc.text)
        doc.spans.forEach { s ->
            val style=when(s.mark) {
                InkMark.BOLD->SpanStyle(fontWeight=FontWeight.Bold)
                InkMark.ITALIC->SpanStyle(fontStyle=FontStyle.Italic)
                InkMark.UNDERLINE->SpanStyle(textDecoration=TextDecoration.Underline)
                InkMark.STRIKE->SpanStyle(textDecoration=TextDecoration.LineThrough)
                InkMark.HIGHLIGHT->SpanStyle(background=highlight)
                InkMark.LINK->SpanStyle(textDecoration=TextDecoration.Underline)
            }
            addStyle(style,s.start,s.end)
        }
    }
}
@Composable internal fun PaperText(value:String,modifier:Modifier=Modifier,heading:Boolean=false,small:Boolean=false,rich:Boolean=false) {
    val g=LocalGrid.current;val den=LocalDensity.current
    val style=bodyStyle(heading,small).copy(lineHeight=with(den){g.row.toFloat().toSp()},
        lineHeightStyle=LineHeightStyle(LineHeightStyle.Alignment.Proportional,LineHeightStyle.Trim.Both))
    val text=remember(value,rich){if(rich)annotated(value)else AnnotatedString(value)}
    Text(text,modifier.paperAligned(),style=style)
}
@Composable internal fun AppearancePreview(a:Appearance) {
    CompositionLocalProvider(LocalAppearance provides a) {
        val grid=paperGrid()
        CompositionLocalProvider(LocalGrid provides grid) {
            val scroll=rememberScrollState()
            Column(Modifier.fillMaxWidth().height(132.dp).clip(RoundedCornerShape(8.dp)).sheet(scroll).verticalScroll(scroll).padding(horizontal=28.dp)) {
                PaperText("Листамия",heading=true)
                PaperText("○ Подготовить документы")
                PaperText("✓ Позвонить")
            }
        }
    }
}
@Composable internal fun SettingsDialog(a:Appearance,onChange:(Appearance)->Unit,height:Dp,onUpdates:()->Unit,
    onDevices:()->Unit,onClose:()->Unit,version:String) {
    var section by remember { mutableStateOf("") }
    val options=listOf("Бумага и блокнот","Шрифты записей","Шрифты заголовков","Цвет чернил","Тема приложения","Устройства","Обновления")
    AlertDialog(onDismissRequest={if(section.isEmpty())onClose()else section=""},title={Text(section.ifEmpty{"Настройки"})},
        text={Column(Modifier.fillMaxWidth().heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            when(section) {
                ""->{options.forEach{label->OutlinedButton(onClick={when(label){"Обновления"->{onClose();onUpdates()};"Устройства"->{onClose();onDevices()};else->section=label}},modifier=Modifier.fillMaxWidth()){Text(label)}};Text("Windows · "+version)}
                "Бумага и блокнот"->{Paper.entries.forEach{paper->Row(Modifier.fillMaxWidth().clickable{onChange(a.copy(paper=paper))}){RadioButton(a.paper==paper,{onChange(a.copy(paper=paper))});Text(paper.label,Modifier.padding(top=12.dp))}};Row{Checkbox(a.texture,{onChange(a.copy(texture=it))});Text("Текстура бумаги",Modifier.padding(top=12.dp))};AppearancePreview(a)}
                "Шрифты записей","Шрифты заголовков"->{val heading=section=="Шрифты заголовков";val hand=if(heading)a.headingHandwriting else a.handwriting
                    listOf(false,true).forEach{h->Row(Modifier.fillMaxWidth().clickable{onChange(if(heading)a.copy(headingHandwriting=h)else a.copy(handwriting=h))}){RadioButton(hand==h,{onChange(if(heading)a.copy(headingHandwriting=h)else a.copy(handwriting=h))});Text(if(h)"Рукописный"else"Печатный",Modifier.padding(top=12.dp),fontFamily=if(h)Handwriting else FontFamily.Default,fontSize=20.sp,fontWeight=if(heading)FontWeight.Bold else FontWeight.Normal)}};AppearancePreview(a)}
                "Цвет чернил"->{Ink.entries.forEach{ink->Row{RadioButton(a.ink==ink,{onChange(a.copy(ink=ink))});Text(ink.label,Modifier.padding(top=12.dp),color=Color(if(a.dark)ink.dark else ink.light))}};AppearancePreview(a)}
                "Тема приложения"->{listOf(false,true).forEach{dark->Row{RadioButton(a.dark==dark,{onChange(a.copy(dark=dark))});Text(if(dark)"Тёмная"else"Светлая",Modifier.padding(top=12.dp))}};AppearancePreview(a)}
            }
        }},confirmButton={TextButton(onClick={if(section.isEmpty())onClose()else section=""}){Text(if(section.isEmpty())"Закрыть"else"Назад")}})
}
