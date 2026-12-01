package com.listamia.app.domain

import com.listamia.app.data.TaskCategory

enum class TaskField { TITLE, CATEGORY, DATE, START_TIME, END_TIME }

data class TaskFieldError(val field: TaskField, val message: String)

object TaskValidator {
    fun check(
        title: String,
        category: TaskCategory?,
        dateEpochDay: Long?,
        startMinute: Int? = null,
        endMinute: Int? = null,
        durationDays:Int=0,
    ): List<TaskFieldError> = buildList {
        if (title.isBlank()) add(TaskFieldError(TaskField.TITLE, "Введите название задачи"))
        if (category == null) add(TaskFieldError(TaskField.CATEGORY, "Выберите категорию"))
        if (dateEpochDay == null) add(TaskFieldError(TaskField.DATE, "Укажите дату"))
        if(durationDays !in 0..366 || (dateEpochDay!=null && runCatching{java.time.LocalDate.ofEpochDay(dateEpochDay+durationDays).year in 1..9999}.getOrDefault(false)==false)) add(TaskFieldError(TaskField.DATE,"Дата окончания должна быть не раньше начала и не дальше 366 дней"))
        if (startMinute != null && startMinute !in 0..1439)
            add(TaskFieldError(TaskField.START_TIME, "Некорректное время начала"))
        if (endMinute != null && endMinute !in 0..1439)
            add(TaskFieldError(TaskField.END_TIME, "Некорректное время окончания"))
        if (endMinute != null && startMinute == null)
            add(TaskFieldError(TaskField.START_TIME, "Укажите время начала интервала"))
        if (startMinute != null && endMinute != null &&
            startMinute in 0..1439 && endMinute in 0..1439 && endMinute <= startMinute && durationDays==0
        ) {
            add(TaskFieldError(TaskField.END_TIME, "Конец интервала должен быть позже начала"))
        }
    }
}
