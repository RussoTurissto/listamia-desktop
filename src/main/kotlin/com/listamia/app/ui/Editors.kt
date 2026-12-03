package com.listamia.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import com.listamia.app.data.*
import com.listamia.app.domain.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*

internal object EditorRules {
    private val time=Regex("([0-9]{1,2}):([0-9]{2})")
    fun minute(text:String):Int? {
        val m=time.matchEntire(text.trim())?:return null
        val h=m.groupValues[1].toInt();val n=m.groupValues[2].toInt()
        return if(h in 0..23&&n in 0..59)h*60+n else null
    }
    fun display(n:Int?)=n?.let{String.format(Locale.ROOT,"%02d:%02d",it/60,it%60)}.orEmpty()
    fun validOffsets(s:String?):Boolean=s==null||s.isEmpty()||s.split(",").let{p->p.size<=10&&p.all{it.toIntOrNull() in 0..1440}&&p.distinct().size==p.size}
    fun validate(t:TaskEntity):String? {
        if(t.title.trim().length !in 1..500)return "Введите название (до 500 символов)"
        if(t.description.length>100000)return "Описание слишком длинное"
        val day=runCatching{LocalDate.ofEpochDay(t.dateEpochDay)}.getOrNull()?:return "Некорректная дата"
        if(day.year !in 1..9999)return "Некорректная дата"
        TaskValidator.check(t.title,t.category,t.dateEpochDay,t.startMinute,t.endMinute,t.durationDays).firstOrNull()?.let{return it.message}
        if(!TaskChecklist.valid(t.checklistData))return "Проверьте чек-лист"
        if(!validOffsets(t.reminderOffsets)||(t.reminderMinute!=null&&t.reminderMinute !in 0..1439))return "Проверьте напоминания"
        if(!Recurrence.validPattern(t.repeatRule,t.repeatInterval,t.repeatDays))return "Некорректное повторение"
        if(t.repeatCount!=null&&t.repeatCount !in 1..99999)return "Некорректное число повторений"
        if(t.repeatCount!=null&&t.repeatUntilDay!=null)return "Выберите один способ окончания"
        if(t.repeatRule=="NONE"&&(t.repeatCount!=null||t.repeatUntilDay!=null))return "Повторение выключено"
        if(t.repeatUntilDay!=null&&(t.repeatUntilDay<t.dateEpochDay||runCatching{LocalDate.ofEpochDay(t.repeatUntilDay).year !in 1..9999}.getOrDefault(true)))return "Проверьте дату окончания повторений"
        if(t.seriesId!=null&&t.repeatRule!="NONE")return "Редактируется экземпляр серии"
        if(t.repeatRule!="NONE"&&runCatching{Recurrence.nextDates(t.repeatRule,t.repeatInterval,t.repeatDays,day,t.repeatUntilDay,t.repeatCount,1).isEmpty()}.getOrDefault(true))return "Нет подходящих дат повторения"
        return null
    }
}
private val dateFormat=DateTimeFormatter.ofPattern("d MMMM yyyy",Locale.forLanguageTag("ru-RU"))
private fun LocalDate.label()=format(dateFormat)
private fun parseDay(s:String)=runCatching{LocalDate.parse(s.trim()).takeIf{it.year in 1..9999}}.getOrNull()
@Composable private fun FieldRow(title:String,value:String,onClick:()->Unit) {
    OutlinedButton(onClick=onClick,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(10.dp),contentPadding=PaddingValues(10.dp)) {
        Column(Modifier.weight(1f)){Text(title,style=MaterialTheme.typography.labelMedium);Text(value.ifBlank{"Не задано"},style=MaterialTheme.typography.bodyMedium)}
        Text("›")
    }
}
@Composable internal fun RichEditor(value:String,onChange:(String)->Unit,label:String,minLines:Int=3,enabled:Boolean=true) {
    val doc=remember(value){RichText.decode(value)}
    var field by remember { mutableStateOf(TextFieldValue(doc.text)) }
    LaunchedEffect(doc.text){if(field.text!=doc.text)field=TextFieldValue(doc.text,TextRange(field.selection.end.coerceIn(0,doc.text.length)))}
    var toolbar by remember { mutableStateOf(false) };var linkOpen by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") };var linkRange by remember { mutableStateOf(TextRange.Zero) }
    var limit by remember { mutableStateOf(false) }
    val start=field.selection.min;val end=field.selection.max
    val selected=start<end&&end<=doc.text.length&&field.text==doc.text
    fun apply(next:RichDocument,range:TextRange=field.selection) {
        val encoded=RichText.encode(next)
        if(encoded.length>100000){limit=true;return}
        limit=false;field=TextFieldValue(next.text,range);onChange(encoded)
    }
    Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));TextButton(onClick={toolbar=!toolbar},enabled=enabled){Text(if(toolbar)"Скрыть оформление"else"Форматирование")}}
        if(toolbar){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                listOf("Ж" to InkMark.BOLD,"К" to InkMark.ITALIC,"Ч̲" to InkMark.UNDERLINE,"З̶" to InkMark.STRIKE).forEach{(symbol,mark)->
                    TextButton(onClick={apply(RichText.toggle(doc,start,end,mark))},enabled=enabled&&selected,contentPadding=PaddingValues(3.dp)){Text(symbol)}
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                TextButton(onClick={apply(RichText.toggle(doc,start,end,InkMark.HIGHLIGHT))},enabled=enabled&&selected,contentPadding=PaddingValues(3.dp)){Text("Маркер")}
                TextButton(onClick={linkRange=TextRange(start,end);url=doc.text.substring(start,end).takeIf(RichText::safeLink).orEmpty();linkOpen=true},enabled=enabled&&selected,contentPadding=PaddingValues(3.dp)){Text("Ссылка")}
                listOf(false,true).forEach{numbered->TextButton(onClick={val (next,pos)=RichText.list(doc,start,end,numbered);apply(next,TextRange(pos))},enabled=enabled&&field.text==doc.text,contentPadding=PaddingValues(3.dp)){Text(if(numbered)"1."else"•")}}
            }
        }
        val transform=VisualTransformation{input->TransformedText(if(input.text==doc.text)annotated(value,MaterialThemePlaceholder.highlight)else AnnotatedString(input.text),OffsetMapping.Identity)}
        OutlinedTextField(field,{next->
            val encoded=RichText.encode(RichText.edit(doc,next.text))
            if(encoded.length<=100000){field=next;limit=false;onChange(encoded)}else limit=true
        },modifier=Modifier.fillMaxWidth(),enabled=enabled,minLines=minLines,maxLines=8,textStyle=bodyStyle(),
            visualTransformation=transform)
        if(limit)Text("Достигнут предел размера записи",color=MaterialTheme.colorScheme.error)
    }
    if(linkOpen)DiaryDialog(onDismissRequest={linkOpen=false},title={Text("Ссылка")},text={OutlinedTextField(url,{url=it.take(2048)},label={Text("https://")},singleLine=true)},
        confirmButton={Button(enabled=RichText.safeLink(url.trim())&&linkRange.max<=doc.text.length,onClick={apply(RichText.toggle(doc,linkRange.min,linkRange.max,InkMark.LINK,url.trim()),linkRange);linkOpen=false}){Text("Применить")}},
        dismissButton={TextButton(onClick={linkOpen=false}){Text("Отмена")}})
}
private object MaterialThemePlaceholder { val highlight=androidx.compose.ui.graphics.Color(0xFFDBC36A) }

@Composable internal fun TaskEditorDialog(store:DiaryStore,day:LocalDate,original:TaskEntity?,height:Dp,onClose:()->Unit,onSaved:()->Unit) {
    val categories = remember(store) { store.categories() }
    val seed=remember(original){original?:TaskEntity.create(day,"",TaskCategory.PERSONAL)}
    var draft by remember(seed){mutableStateOf(seed)}
    var panel by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    var discard by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val attachments=rememberAttachmentDraft(store,"task:"+seed.id)
    fun close(){if(!busy){if(draft!=seed||attachments.dirty)discard=true else onClose()}}
    fun save(){
        if(busy)return
        val updated=draft.copy(title=draft.title.trim(),updatedAtEpochMillis=System.currentTimeMillis(),
            checklistData=if(draft.repeatRule=="NONE")draft.checklistData else TaskChecklist.reset(draft.checklistData))
        val problem=EditorRules.validate(updated);if(problem!=null){error=problem;return}
        busy=true;error=null
        scope.launch {
            try{withContext(Dispatchers.IO){store.save(updated,attachments.changes(),expected=original)};onSaved()}
            catch(e:Exception){if(e is CancellationException)throw e;error=e.message?:"Не удалось сохранить задачу"}
            finally{busy=false}
        }
    }
    if(panel==null&&!discard)DiaryDialog(onDismissRequest={close()},title={Text(if(original==null)"Новая задача"else"Редактирование задачи")},
        text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            OutlinedTextField(draft.title,{draft=draft.copy(title=it.take(500))},label={Text("Название задачи *")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy)
            FieldRow("Категория",categories.find { it.id == draft.categoryKey() }?.title ?: draft.categoryKey()){if(!busy)panel="category"}
            FieldRow("Дата начала",LocalDate.ofEpochDay(draft.dateEpochDay).label()){if(!busy)panel="startDate"}
            FieldRow("Дата окончания",if(draft.durationDays==0)"В тот же день"else LocalDate.ofEpochDay(draft.endDay()).label()){if(!busy)panel="endDate"}
            FieldRow("Время начала",EditorRules.display(draft.startMinute)){if(!busy)panel="startTime"}
            FieldRow("Время окончания",EditorRules.display(draft.endMinute)){if(!busy)panel="endTime"}
            Row(verticalAlignment=Alignment.CenterVertically){RoundCheckbox(draft.priority,{draft=draft.copy(priority=it)},enabled=!busy);Text("Приоритетная задача")}
            FieldRow("Напоминания",when(draft.reminderOffsets){null->"По умолчанию";""->"Выключены";else->draft.reminderOffsets.orEmpty()+" мин."}){if(!busy)panel="reminder"}
            if(draft.seriesId==null)FieldRow("Повторение",RepeatRule.entries.firstOrNull{it.name==draft.repeatRule}?.label.orEmpty()){if(!busy)panel="repeat"} else Text("Редактируется только этот экземпляр серии")
            FieldRow("Чек-лист",if(draft.checklistData.isEmpty())"Добавить"else TaskChecklist.summary(draft.checklistData)){if(!busy)panel="checklist"}
            FieldRow("Вложения",attachments.count.toString()){if(!busy)panel="attachments"}
            RichEditor(draft.description,{draft=draft.copy(description=it)},"Описание",3,!busy)
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }},confirmButton={Button(onClick={save()},enabled=!busy&&!attachments.busy,modifier=Modifier.width(110.dp)){Text("Сохранить")}},
        dismissButton={OutlinedButton(onClick={close()},enabled=!busy,modifier=Modifier.width(110.dp)){Text("Отмена")}})
    when(panel){
        "category" -> DiaryDialog(onDismissRequest={panel=null}, title={Text("Категория")},
            text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState())) {
                categories.forEach { item ->
                    TextButton(onClick={
                        draft = draft.copy(category=TaskCategory.entries.find { it.name == item.id } ?: TaskCategory.PERSONAL,
                            customCategoryId=item.id.takeUnless { item.builtIn })
                        panel=null
                    }) { Text(item.title) }
                }
            }}, confirmButton={TextButton(onClick={panel=null}) { Text("Назад") }})
        "startDate","endDate"->DateEditor(if(panel=="startDate")LocalDate.ofEpochDay(draft.dateEpochDay)else LocalDate.ofEpochDay(draft.endDay()),{panel=null}){value->
            if(panel=="startDate")draft=draft.copy(dateEpochDay=value.toEpochDay()) else {
                val duration=value.toEpochDay()-draft.dateEpochDay
                if(duration !in 0..366){error="Окончание должно быть в пределах 366 дней после начала";panel=null;return@DateEditor}
                draft=draft.copy(durationDays=duration.toInt())
            };panel=null
        }
        "startTime","endTime"->TimeEditor(if(panel=="startTime")draft.startMinute else draft.endMinute,{panel=null}){v->
            if(panel=="startTime")draft=draft.copy(startMinute=v,endMinute=if(v==null)null else draft.endMinute)
            else draft=draft.copy(endMinute=v)
            panel=null
        }
        "reminder"->ReminderEditor(draft,height,{panel=null}){offsets,minute->draft=draft.copy(reminderOffsets=offsets,reminderMinute=minute);panel=null}
        "repeat"->RepeatEditor(draft,height,{panel=null}){v->draft=v;panel=null}
        "checklist"->ChecklistEditor(draft.checklistData,draft.repeatRule=="NONE",height,{panel=null}){v->draft=draft.copy(checklistData=v);panel=null}
        "attachments"->AttachmentPanel(store,attachments,height,{panel=null})
    }
    if(discard)DiaryDialog(onDismissRequest={discard=false},title={Text("Сохранить изменения?")},text={Text("Несохранённые изменения и новые вложения будут потеряны при выходе без сохранения.")},
        confirmButton={Button(onClick={discard=false;save()}){Text("Сохранить")}},dismissButton={OutlinedButton(onClick=onClose){Text("Выйти без сохранения")}},extraButton={TextButton(onClick={discard=false}){Text("Продолжить")}},stackActions=true)
}
@Composable internal fun DateEditor(initial:LocalDate,onClose:()->Unit,onSave:(LocalDate)->Unit){
    var selected by remember{mutableStateOf(initial)};var month by remember{mutableStateOf(YearMonth.from(initial))}
    var text by remember{mutableStateOf(initial.toString())}
    DiaryDialog(onDismissRequest=onClose,title={Text("Выбрать дату")},text={Column{
        Row(verticalAlignment=Alignment.CenterVertically){TextButton(onClick={month=month.minusMonths(1)}){Text("‹")};Text(month.atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy",Locale.forLanguageTag("ru-RU"))),Modifier.weight(1f));TextButton(onClick={month=month.plusMonths(1)}){Text("›")}}
        Row{listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEach{Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Text(it,fontSize=11.sp)}}}
        val offset=month.atDay(1).dayOfWeek.value-1
        repeat(6){week->Row{repeat(7){i->val n=week*7+i-offset+1;Box(Modifier.weight(1f).height(32.dp),contentAlignment=Alignment.Center){if(n in 1..month.lengthOfMonth()){val d=month.atDay(n);Box(Modifier.size(29.dp).background(if(d==selected)MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,RoundedCornerShape(5.dp)).clickable{selected=d;text=d.toString()},contentAlignment=Alignment.Center){Text(n.toString(),fontSize=12.sp)}}}}}
        }
        OutlinedTextField(text,{text=it.take(10);parseDay(text)?.let{d->selected=d;month=YearMonth.from(d)}},label={Text("ГГГГ-ММ-ДД")},singleLine=true,modifier=Modifier.fillMaxWidth())
    }},confirmButton={Button(enabled=parseDay(text)!=null,onClick={parseDay(text)?.let(onSave)}){Text("Готово")}},dismissButton={TextButton(onClick=onClose){Text("Отмена")}})
}
@Composable private fun TimeEditor(initial:Int?,onClose:()->Unit,onSave:(Int?)->Unit){
    var text by remember{mutableStateOf(EditorRules.display(initial))}
    DiaryDialog(onDismissRequest=onClose,title={Text("Время")},text={Column{OutlinedTextField(text,{text=it.take(5)},label={Text("ЧЧ:ММ")},singleLine=true,isError=text.isNotBlank()&&EditorRules.minute(text)==null);TextButton(onClick={onSave(null)}){Text("Очистить время")}}},
        confirmButton={Button(enabled=text.isBlank()||EditorRules.minute(text)!=null,onClick={onSave(EditorRules.minute(text))}){Text("Готово")}},dismissButton={TextButton(onClick=onClose){Text("Отмена")}})
}
@Composable private fun ReminderEditor(task:TaskEntity,height:Dp,onClose:()->Unit,onSave:(String?,Int?)->Unit) {
    var mode by remember{mutableStateOf(if(task.reminderOffsets==null)0 else if(task.reminderOffsets.isEmpty())1 else 2)}
    var selected by remember{mutableStateOf(task.reminderOffsets?.split(",")?.mapNotNull{it.toIntOrNull()}?.toSet()?:setOf(0))}
    var time by remember{mutableStateOf(EditorRules.display(task.reminderMinute))}
    DiaryDialog(onDismissRequest=onClose,title={Text("Напоминания")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState())){
        listOf("По умолчанию (время задачи или 09:00)","Выключены","Пользовательские").forEachIndexed{i,label->Row(verticalAlignment=Alignment.CenterVertically){RadioButton(i==mode,{mode=i});Text(label)}}
        if(mode==2){listOf(0,5,10,15,30,60,120,1440).forEach{n->Row(verticalAlignment=Alignment.CenterVertically){RoundCheckbox(n in selected,{b->selected=if(b)selected+n else selected-n});Text(if(n==0)"В момент события"else"За "+n+" мин.")}}
            OutlinedTextField(time,{time=it.take(5)},label={Text("Своё время ЧЧ:ММ")},singleLine=true)
        }
        Text("В этой версии напоминания работают, пока Листамия запущена.",style=MaterialTheme.typography.bodySmall)
    }},confirmButton={Button(enabled=mode!=2||(selected.isNotEmpty()&&(time.isBlank()||EditorRules.minute(time)!=null)),onClick={onSave(when(mode){0->null;1->"";else->selected.sorted().joinToString(",")},if(mode==2)EditorRules.minute(time)else null)}){Text("Готово")}},dismissButton={TextButton(onClick=onClose){Text("Отмена")}})
}
@Composable private fun RepeatEditor(task:TaskEntity,height:Dp,onClose:()->Unit,onSave:(TaskEntity)->Unit){
    var rule by remember{mutableStateOf(RepeatRule.entries.firstOrNull{it.name==task.repeatRule}?:RepeatRule.NONE)}
    var interval by remember{mutableStateOf(task.repeatInterval.toString())};var mask by remember{mutableStateOf(task.repeatDays)}
    var monthly by remember{mutableStateOf(task.repeatDays.toString())}
    var endMode by remember{mutableStateOf(if(task.repeatUntilDay!=null)1 else if(task.repeatCount!=null)2 else 0)}
    var until by remember{mutableStateOf(LocalDate.ofEpochDay(task.repeatUntilDay?:task.dateEpochDay).toString())};var count by remember{mutableStateOf((task.repeatCount?:10).toString())}
    var error by remember{mutableStateOf<String?>(null)}
    fun save(){
        val d=when(rule){RepeatRule.WEEKLY->mask;RepeatRule.MONTHLY_DAY,RepeatRule.MONTHLY_WEEKDAY->monthly.toIntOrNull()?:-1;else->0}
        val v=task.copy(repeatRule=rule.name,repeatInterval=if(rule==RepeatRule.NONE)1 else interval.toIntOrNull()?:0,repeatDays=d,
            repeatUntilDay=if(rule!=RepeatRule.NONE&&endMode==1)parseDay(until)?.toEpochDay()else null,
            repeatCount=if(rule!=RepeatRule.NONE&&endMode==2)count.toIntOrNull()else null)
        if(rule!=RepeatRule.NONE&&((endMode==1&&v.repeatUntilDay==null)||(endMode==2&&v.repeatCount==null))){error="Проверьте окончание";return}
        val issue=EditorRules.validate(v.copy(title=v.title.ifBlank{"Черновик"}));if(issue!=null){error=issue;return};onSave(v)
    }
    DiaryDialog(onDismissRequest=onClose,title={Text("Повторение")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
        DiaryDropdown(rule,RepeatRule.entries,{it.label}){r->rule=r;if(r==RepeatRule.WEEKLY&&mask==0)mask=1 shl (LocalDate.ofEpochDay(task.dateEpochDay).dayOfWeek.value-1);if(r==RepeatRule.MONTHLY_DAY)monthly=LocalDate.ofEpochDay(task.dateEpochDay).dayOfMonth.toString();if(r==RepeatRule.MONTHLY_WEEKDAY)monthly="0"}
        if(rule!=RepeatRule.NONE){
            OutlinedTextField(interval,{interval=it.filter(Char::isDigit).take(3)},label={Text("Интервал (1–999)")},singleLine=true)
            if(rule==RepeatRule.WEEKLY)listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEachIndexed{i,label->Row(verticalAlignment=Alignment.CenterVertically){RoundCheckbox(mask and (1 shl i)!=0,{mask=mask xor (1 shl i)});Text(label)}}
            if(rule==RepeatRule.MONTHLY_DAY)OutlinedTextField(monthly,{monthly=it.filter(Char::isDigit).take(2)},label={Text("Число месяца (1–31)")})
            if(rule==RepeatRule.MONTHLY_WEEKDAY){
                val n=monthly.toIntOrNull()?.coerceIn(0,34)?:0
                listOf("Первый","Второй","Третий","Четвёртый","Последний").forEachIndexed{i,v->Row(verticalAlignment=Alignment.CenterVertically){RadioButton(n/7==i,{monthly=(i*7+n%7).toString()});Text(v)}}
                listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEachIndexed{i,v->Row(verticalAlignment=Alignment.CenterVertically){RadioButton(n%7==i,{monthly=(n/7*7+i).toString()});Text(v)}}
            }
            listOf("Без окончания","До даты","Число повторений").forEachIndexed{i,label->Row(verticalAlignment=Alignment.CenterVertically){RadioButton(i==endMode,{endMode=i});Text(label)}}
            if(endMode==1)OutlinedTextField(until,{until=it.take(10)},label={Text("ГГГГ-ММ-ДД")},singleLine=true)
            if(endMode==2)OutlinedTextField(count,{count=it.filter(Char::isDigit).take(5)},label={Text("Число повторений")},singleLine=true)
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={Button(onClick={save()}){Text("Готово")}},dismissButton={TextButton(onClick=onClose){Text("Отмена")}})
}
@Composable private fun ChecklistEditor(value:String,allowDone:Boolean,height:Dp,onClose:()->Unit,onSave:(String)->Unit){
    var items by remember{mutableStateOf(TaskChecklist.decode(value))};var input by remember{mutableStateOf("")}
    DiaryDialog(onDismissRequest=onClose,title={Text("Чек-лист")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState())){
        items.forEach{item->key(item.id){Row(verticalAlignment=Alignment.CenterVertically){if(allowDone)RoundCheckbox(item.done,{b->items=items.map{if(it.id==item.id)it.copy(done=b)else it}});Text(item.text,Modifier.weight(1f));TextButton(onClick={items=items.filterNot{it.id==item.id}}){Text("×")}}}}
        OutlinedTextField(input,{input=it.take(TaskChecklist.MAX_TEXT)},label={Text("Подзадача")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Button(enabled=input.isNotBlank()&&items.size<TaskChecklist.MAX_ITEMS&&input.none{it.isISOControl()},onClick={items=items+TaskChecklist.newItem(input);input=""}){Text("Добавить")}
    }},confirmButton={Button(onClick={onSave(TaskChecklist.encode(items))}){Text("Готово")}},dismissButton={TextButton(onClick=onClose){Text("Отмена")}})
}

@Composable internal fun NoteEditorDialog(store:DiaryStore,day:LocalDate,initial:String,height:Dp,onClose:()->Unit,onDay:(LocalDate)->Unit){
    key(day){
        var draft by remember{mutableStateOf(initial)}
        var lastSaved by remember{mutableStateOf(initial)}
        var stale by remember{mutableStateOf(false)}
        @Suppress("DEPRECATION")
        val noteClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
        var showAttachments by remember{mutableStateOf(false)};var delete by remember{mutableStateOf(false)}
        val attachments=rememberAttachmentDraft(store,"note:"+day.toEpochDay())
        val scope=rememberCoroutineScope()
        var autosave by remember{mutableStateOf<Job?>(null)}
        val lock=remember{kotlinx.coroutines.sync.Mutex()}
        fun schedule(value:String){
            draft=value;autosave?.cancel()
            autosave=scope.launch{delay(500);try{
                lock.lock()
                try {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        withContext(Dispatchers.IO) {
                            store.saveNote(DailyNoteEntity(day.toEpochDay(),value,System.currentTimeMillis()), expectedContent = lastSaved)
                        }
                        lastSaved = value
                        stale = false
                        error = null
                    }
                } finally { lock.unlock() }
            }catch(e:Exception){
                if(e is CancellationException)throw e
                stale=e is NoteChangedWhileEditing
                error=e.message?:"Не удалось сохранить заметку"
            }}
        }
        fun finish(next:LocalDate?=null,remove:Boolean=false){
            if(busy||attachments.busy)return
            busy=true;scope.launch{
                try{
                    autosave?.cancelAndJoin()
                    lock.lock()
                    try {
                        withContext(Dispatchers.IO) {
                            if(remove) store.deleteNote(day.toEpochDay(), expectedContent = lastSaved)
                            else store.saveNote(DailyNoteEntity(day.toEpochDay(),draft,System.currentTimeMillis()),
                                attachments.changes(), expectedContent = lastSaved)
                        }
                    } finally { lock.unlock() }
                    if(next==null)onClose()else onDay(next)
                }catch(e:Exception){
                    if(e is CancellationException)throw e
                    stale=e is NoteChangedWhileEditing
                    error=e.message?:"Не удалось сохранить заметку"
                    delete=false
                }
                finally{busy=false}
            }
        }
        if(!showAttachments&&!delete)DiaryDialog(onDismissRequest={finish()},title={Text("Заметки дня")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState())){
            Row(verticalAlignment=Alignment.CenterVertically){TextButton(onClick={finish(day.minusDays(1))},enabled=!busy){Text("‹")};Text(day.label(),Modifier.weight(1f));TextButton(onClick={finish(day.plusDays(1))},enabled=!busy){Text("›")}}
            FieldRow("Вложения",attachments.count.toString()){if(!busy)showAttachments=true}
            RichEditor(draft,{schedule(it)},"Записи дня",4,!busy)
            Text(if(draft==lastSaved)"Текст сохранён"else"Сохранение…",style=MaterialTheme.typography.bodySmall)
            if(draft.isNotEmpty()||attachments.count>0)TextButton(onClick={delete=true},enabled=!busy){Text("Удалить заметку",color=MaterialTheme.colorScheme.error)}
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            if(stale){
                TextButton(onClick={noteClipboard.setText(androidx.compose.ui.text.AnnotatedString(RichText.plain(draft)))}) {
                    Text("Скопировать текст черновика")
                }
                TextButton(onClick=onClose){Text("Закрыть без сохранения черновика")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }},confirmButton={Button(onClick={finish()},enabled=!busy&&!attachments.busy){Text("Готово")}})
        if(showAttachments)AttachmentPanel(store,attachments,height,{showAttachments=false})
        if(delete)DiaryDialog(onDismissRequest={if(!busy)delete=false},title={Text("Удалить заметку и вложения?")},confirmButton={Button(onClick={finish(remove=true)},enabled=!busy){Text("Удалить")}},dismissButton={TextButton(onClick={delete=false},enabled=!busy){Text("Отмена")}})
    }
}
