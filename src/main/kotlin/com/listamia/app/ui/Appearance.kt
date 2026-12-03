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
// Same heading modes, palette and suggested colours as Listamia Android.
internal enum class HeadingColorMode(val label:String) {
    UNIFORM("Единый цвет"), IMPORTANCE("По значимости"), INDIVIDUAL("Индивидуальный")
}
internal enum class HeadingSection(val label:String,val suggested:Int) {
    PRIORITY("Приоритетные",0xFFA43737.toInt()), WORK("Работа",0xFF315C91.toInt()),
    PERSONAL("Личные",0xFF36734C.toInt()), NOTES("Заметки дня",0xFF79509A.toInt())
}
internal val headingPalette = listOf("Автоматический" to null, "Чёрный" to 0xFF292929.toInt(),
    "Коричневый" to 0xFF79513B.toInt(), "Синий" to 0xFF28558C.toInt(),
    "Зелёный" to 0xFF326B45.toInt(), "Красный" to 0xFFA43737.toInt(),
    "Бордовый" to 0xFF8C3448.toInt(), "Фиолетовый" to 0xFF7950A0.toInt(),
    "Графитовый" to 0xFF63656D.toInt(), "Золотистый" to 0xFFA17A32.toInt())
internal fun parseHeadingHex(value:String):Int? = value.removePrefix("#").takeIf {
    it.length==6 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }
}?.toIntOrNull(16)?.or(0xFF000000.toInt())
private fun colorHex(color:Int) = String.format(java.util.Locale.ROOT,"%06X",color and 0xFFFFFF)
internal fun headingColorLabel(color:Int?):String = headingPalette.firstOrNull { it.second==color }?.first
    ?: if(color==null) "Автоматический" else "#"+colorHex(color)

internal data class Appearance(val paper:Paper=Paper.LINED,val ink:Ink=Ink.DEFAULT,
    val handwriting:Boolean=false,val headingHandwriting:Boolean=false,val texture:Boolean=true,val dark:Boolean=false,
    val headingColorMode:HeadingColorMode=HeadingColorMode.UNIFORM,val headingColor:Int?=null,
    val priorityColor:Int?=null,val workColor:Int?=null,val personalColor:Int?=null,val notesColor:Int?=null,
    val header:DiaryHeader=DiaryHeader.NONE, val headerHeight:HeaderHeight=HeaderHeight.COMPACT) {
    fun sectionColor(section:HeadingSection):Int? = when(section) {
        HeadingSection.PRIORITY -> priorityColor; HeadingSection.WORK -> workColor
        HeadingSection.PERSONAL -> personalColor; HeadingSection.NOTES -> notesColor
    }
    fun withSectionColor(section:HeadingSection,color:Int?):Appearance = when(section) {
        HeadingSection.PRIORITY -> copy(priorityColor=color); HeadingSection.WORK -> copy(workColor=color)
        HeadingSection.PERSONAL -> copy(personalColor=color); HeadingSection.NOTES -> copy(notesColor=color)
    }
    fun rawHeadingColor(section:HeadingSection?):Int? = when(headingColorMode) {
        HeadingColorMode.UNIFORM -> headingColor
        HeadingColorMode.IMPORTANCE -> section?.suggested ?: headingColor
        HeadingColorMode.INDIVIDUAL -> if(section==null) headingColor else sectionColor(section)
    }
    // Keep the six original fields; new fields are optional when reading old preferences.
    fun encode()=listOf(paper.name,ink.name,handwriting,headingHandwriting,texture,dark,headingColorMode.name,
        headingColor?.let(::colorHex) ?: "-",priorityColor?.let(::colorHex) ?: "-",
        workColor?.let(::colorHex) ?: "-",personalColor?.let(::colorHex) ?: "-",notesColor?.let(::colorHex) ?: "-",header.name,headerHeight.name).joinToString("|")
    companion object {
        fun decode(raw:String?,dark:Boolean=false):Appearance {
            val p=raw?.split('|') ?: return Appearance(dark=dark)
            if(p.size<6)return Appearance(dark=dark)
            val original=runCatching { Appearance(Paper.valueOf(p[0]),Ink.valueOf(p[1]),p[2].toBooleanStrict(),p[3].toBooleanStrict(),p[4].toBooleanStrict(),p[5].toBooleanStrict()) }.getOrElse { return Appearance(dark=dark) }
            val mode=HeadingColorMode.entries.firstOrNull{it.name==p.getOrNull(6)} ?: HeadingColorMode.UNIFORM
            fun color(index:Int)=p.getOrNull(index)?.let(::parseHeadingHex)
            return original.copy(headingColorMode=mode,headingColor=color(7),priorityColor=color(8),
                workColor=color(9),personalColor=color(10),notesColor=color(11),
                header=DiaryHeader.entries.find { it.name==p.getOrNull(12) } ?: DiaryHeader.NONE,
                headerHeight=HeaderHeight.entries.find { it.name==p.getOrNull(13) } ?: HeaderHeight.COMPACT)
        }
        fun read(store:DiaryStore)=decode(store.preference("appearance.v1"),store.preference("theme")=="DARK")
    }
}
internal fun headingContrast(color:Color,background:Color):Float {
    val a=color.luminance();val b=background.luminance()
    return (maxOf(a,b)+.05f)/(minOf(a,b)+.05f)
}
internal fun readableHeadingColor(preferred:Color,background:Color):Color {
    if(headingContrast(preferred,background)>=4.5f)return preferred
    val target=if(headingContrast(Color.Black,background)>=headingContrast(Color.White,background))Color.Black else Color.White
    var lo=0f;var hi=1f
    repeat(14){val mid=(lo+hi)/2f;if(headingContrast(lerp(preferred,target,mid),background)>=4.5f)hi=mid else lo=mid}
    return lerp(preferred,target,hi)
}
internal fun paperHeadingColor(a:Appearance,section:HeadingSection?):Color {
    val background=Color(if(a.dark)a.paper.dark else a.paper.light)
    val raw=a.rawHeadingColor(section)?.let{Color(it)} ?: Color(if(a.dark)Ink.DEFAULT.dark else Ink.DEFAULT.light)
    return readableHeadingColor(raw,background)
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
    val density = LocalDensity.current
    val textureBrush = remember(a.paper,a.texture,ink,density) {
        if (!a.texture) null else with(density) {
            val side=256.dp.roundToPx().coerceAtLeast(1)
            val tile=ImageBitmap(side,side)
            val canvas=Canvas(tile)
            val paint=Paint().apply { strokeWidth=.55.dp.toPx() }
            val random=Random(407+a.paper.ordinal)
            repeat(48) {
                val start=Offset(random.nextFloat()*side,random.nextFloat()*side)
                paint.color=ink.copy(alpha=.025f+.022f*random.nextFloat())
                canvas.drawLine(start,start+Offset((random.nextFloat()-.5f)*5.dp.toPx(),.45.dp.toPx()),paint)
            }
            ShaderBrush(ImageShader(tile,TileMode.Repeated,TileMode.Repeated))
        }
    }
    val dotBrush = remember(a.paper,grid.pitch,ink,density) {
        if(a.paper!=Paper.DOTS) null else {
            val side=grid.pitch.coerceAtLeast(1)
            val tile=ImageBitmap(side,side)
            val paint=Paint().apply {color=ink.copy(alpha=.19f)}
            Canvas(tile).drawCircle(Offset(side/2f,side/2f),with(density){.65.dp.toPx()},paint)
            ShaderBrush(ImageShader(tile,TileMode.Repeated,TileMode.Repeated))
        }
    }
    return then(remember(a,grid,scroll,paper,ink,textureBrush,dotBrush) { Modifier.drawWithCache {
        val w=size.width;val h=size.height
        val step=grid.pitch.toFloat().coerceAtLeast(1f)
        val left=24.dp.toPx();val right=w-8.dp.toPx()
        val ruleWidth=.65.dp.toPx()
        val rule=ink.copy(alpha=.19f)
        val horizontal=Path();val vertical=Path()
        if(a.paper !in setOf(Paper.PLAIN,Paper.BOTANICAL,Paper.DOTS)&&right>left){
            var y=0f
            while(y<h){
                horizontal.moveTo(left,y);horizontal.lineTo(right,y)
                y+=step
            }
            if(a.paper==Paper.GRID){var x=left;while(x<right){vertical.moveTo(x,0f);vertical.lineTo(x,h);x+=step}}
        }
        val vintage=if(a.paper==Paper.VINTAGE)Brush.radialGradient(listOf(Color.Transparent,Color(0xFF806D55).copy(alpha=.17f)),radius=maxOf(w,h).coerceAtLeast(1f)*.65f) else null
        onDrawBehind {
            drawRect(paper)
            textureBrush?.let { drawRect(it) }
            vintage?.let { drawRect(it) }
            if(a.paper in setOf(Paper.MARGIN,Paper.PARCHMENT))drawLine(Color(0xFFBA6470).copy(alpha=.55f),Offset(18.dp.toPx(),0f),Offset(18.dp.toPx(),h),1.dp.toPx())
            if(a.paper==Paper.SPIRAL){var y=26.dp.toPx();while(y<h){drawCircle(ink.copy(alpha=.4f),4.dp.toPx(),Offset(8.dp.toPx(),y));drawOval(ink.copy(alpha=.5f),Offset(0f,y-4.dp.toPx()),Size(15.dp.toPx(),8.dp.toPx()),style=Stroke(2.dp.toPx()));y+=30.dp.toPx()}}
            if(a.paper==Paper.WATERCOLOR){var x=8.dp.toPx();while(x<w-8.dp.toPx()){drawCircle(ink.copy(alpha=.24f),.7.dp.toPx(),Offset(x,4.dp.toPx()));x+=4.dp.toPx()}}
            if(a.paper !in setOf(Paper.PLAIN,Paper.BOTANICAL)&&right>left){
                val phase=((step-grid.inset-scroll.value)%step+step)%step
                clipRect {
                    translate(top=phase) {
                        if(dotBrush!=null) {
                            clipRect(left=left-ruleWidth,right=right) {
                                translate(left=left-step/2,top=-step/2) {
                                    drawRect(dotBrush,topLeft=Offset.Zero,size=Size((right-left+step).coerceAtLeast(0f),h+step))
                                }
                            }
                        } else drawPath(horizontal,rule,style=Stroke(ruleWidth))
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
    val appearance=LocalAppearance.current
    val section=if(heading)HeadingSection.entries.firstOrNull{it.label==value}else null
    val color=if(heading)remember(appearance,section){paperHeadingColor(appearance,section)}else style.color
    Text(text,modifier.paperAligned(),style=style,color=color)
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
@Composable private fun HeadingPreview(a:Appearance) {
    CompositionLocalProvider(LocalAppearance provides a) {
        val grid=paperGrid()
        CompositionLocalProvider(LocalGrid provides grid) {
            val scroll=rememberScrollState()
            Column(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(8.dp)).sheet(scroll)
                .verticalScroll(scroll).padding(horizontal=28.dp)) {
                HeadingSection.entries.forEach { PaperText(it.label,heading=true) }
                PaperText("Обычный текст")
            }
        }
    }
}
@Composable private fun HeadingColorPicker(a:Appearance,selected:Int?,onSelect:(Int?)->Unit) {
    var hex by remember(selected) { mutableStateOf(selected?.let(::colorHex) ?: "332B28") }
    val parsed=parseHeadingHex(hex)
    val background=Color(if(a.dark)a.paper.dark else a.paper.light)
    headingPalette.chunked(2).forEach { entries ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            entries.forEach { (name,color) ->
                Row(Modifier.weight(1f).clickable{onSelect(color)},verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(selected==color,{onSelect(color)})
                    Box(Modifier.size(17.dp).clip(RoundedCornerShape(4.dp)).background(
                        readableHeadingColor(color?.let{Color(it)} ?: Color(if(a.dark)Ink.DEFAULT.dark else Ink.DEFAULT.light),background)))
                    Text(name,Modifier.padding(start=5.dp),fontSize=12.sp)
                }
            }
        }
    }
    OutlinedTextField(hex,{value->if(value.length<=7)hex=value},label={Text("Свой цвет · HEX")},singleLine=true,
        isError=parsed==null,modifier=Modifier.fillMaxWidth())
    OutlinedButton(onClick={parsed?.let{onSelect(it)}},enabled=parsed!=null,modifier=Modifier.fillMaxWidth()){Text("Применить цвет")}
}
@Composable internal fun SettingsDialog(a:Appearance,onChange:(Appearance)->Unit,height:Dp,onUpdates:()->Unit,
    onDevices:()->Unit,onClose:()->Unit,version:String,store:DiaryStore,
    categories:List<com.listamia.app.data.DiaryCategory>,lanProbe:LanProbeState?=null,onBackup:()->Unit={},onCategoriesChanged:()->Unit) {
    var section by remember { mutableStateOf("") }
    var colorTarget by remember { mutableStateOf<String?>(null) }
    fun back() { if(colorTarget!=null)colorTarget=null else if(section.isEmpty())onClose()else section="" }
    if (section == "Подключение Android" && lanProbe != null) {
        DiaryDialog(onDismissRequest=::back, title={Text("Подключение Android")},
            text={LanProbeSettings(lanProbe, ::back)}, confirmButton={}, hideActions=true)
        return
    }
    val target=colorTarget
    val targetSection=HeadingSection.entries.firstOrNull{it.name==target}
    val options=listOf("Бумага и блокнот","Шрифты записей","Шрифты заголовков","Цвет чернил","Цвет заголовков","Тема приложения","Верхняя заставка","Категории задач","Уведомления","Запуск приложения","Устройства","Резервные копии","Обновления") +
        listOfNotNull("Подключение Android".takeIf { lanProbe != null })
    DiaryDialog(onDismissRequest=::back,title={Text(if(target!=null)targetSection?.label ?: "Общий цвет" else section.ifEmpty{"Настройки"})},
        text={val menuScroll=key(section,target){rememberScrollState()};Column(Modifier.fillMaxWidth().heightIn(max=height).verticalScroll(menuScroll),verticalArrangement=Arrangement.spacedBy(8.dp)){
            when(section) {
                ""->{options.forEach{label->OutlinedButton(onClick={when(label){"Обновления"->{onClose();onUpdates()};"Устройства"->{onClose();onDevices()};"Резервные копии"->{onClose();onBackup()};else->section=label}},modifier=Modifier.fillMaxWidth()){Text(label)}};Text("Windows · "+version)}
                "Верхняя заставка" -> HeaderSettings(a,onChange)
                "Категории задач" -> CategorySettings(store,categories,onCategoriesChanged)
                "Запуск приложения" -> StartupSettings()
                "Уведомления" -> DailyReminderSettingsContent(store)
                "Подключение Android" -> lanProbe?.let { LanProbeSettings(it) }
                "Бумага и блокнот"->{Paper.entries.forEach{paper->Row(Modifier.fillMaxWidth().clickable{onChange(a.copy(paper=paper))}){RadioButton(a.paper==paper,{onChange(a.copy(paper=paper))});Text(paper.label,Modifier.padding(top=12.dp))}};Row{RoundCheckbox(a.texture,{onChange(a.copy(texture=it))});Text("Текстура бумаги",Modifier.padding(top=12.dp))};AppearancePreview(a)}
                "Шрифты записей","Шрифты заголовков"->{val heading=section=="Шрифты заголовков";val hand=if(heading)a.headingHandwriting else a.handwriting
                    listOf(false,true).forEach{h->Row(Modifier.fillMaxWidth().clickable{onChange(if(heading)a.copy(headingHandwriting=h)else a.copy(handwriting=h))}){RadioButton(hand==h,{onChange(if(heading)a.copy(headingHandwriting=h)else a.copy(handwriting=h))});Text(if(h)"Рукописный"else"Печатный",Modifier.padding(top=12.dp),fontFamily=if(h)Handwriting else FontFamily.Default,fontSize=20.sp,fontWeight=if(heading)FontWeight.Bold else FontWeight.Normal)}};AppearancePreview(a)}
                "Цвет чернил"->{Ink.entries.forEach{ink->Row{RadioButton(a.ink==ink,{onChange(a.copy(ink=ink))});Text(ink.label,Modifier.padding(top=12.dp),color=Color(if(a.dark)ink.dark else ink.light))}};AppearancePreview(a)}
                "Цвет заголовков"->{
                    if(target!=null) {
                        val selected=if(targetSection==null)a.headingColor else a.sectionColor(targetSection)
                        HeadingColorPicker(a,selected){color->onChange(if(targetSection==null)a.copy(headingColor=color)else a.withSectionColor(targetSection,color))}
                    } else {
                        HeadingColorMode.entries.forEach { mode ->
                            Row(Modifier.fillMaxWidth().clickable{onChange(a.copy(headingColorMode=mode))},verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(a.headingColorMode==mode,{onChange(a.copy(headingColorMode=mode))});Text(mode.label)
                            }
                        }
                        when(a.headingColorMode) {
                            HeadingColorMode.UNIFORM -> OutlinedButton(onClick={colorTarget="UNIFORM"},modifier=Modifier.fillMaxWidth()){Text("Общий цвет: "+headingColorLabel(a.headingColor))}
                            HeadingColorMode.INDIVIDUAL -> HeadingSection.entries.forEach { item ->
                                OutlinedButton(onClick={colorTarget=item.name},modifier=Modifier.fillMaxWidth()){Text(item.label+": "+headingColorLabel(a.sectionColor(item)))}
                            }
                            HeadingColorMode.IMPORTANCE -> Text("Красный — приоритеты, синий — работа, зелёный — личные, фиолетовый — заметки.",fontSize=12.sp)
                        }
                    }
                    Text("Предпросмотр",fontWeight=FontWeight.Bold)
                    HeadingPreview(a)
                }
                "Тема приложения"->{listOf(false,true).forEach{dark->Row{RadioButton(a.dark==dark,{onChange(a.copy(dark=dark))});Text(if(dark)"Тёмная"else"Светлая",Modifier.padding(top=12.dp))}};AppearancePreview(a)}
            }
        }},confirmButton={TextButton(onClick=::back){Text(if(target!=null)"Готово"else if(section.isEmpty())"Закрыть"else"Назад")}})
}
