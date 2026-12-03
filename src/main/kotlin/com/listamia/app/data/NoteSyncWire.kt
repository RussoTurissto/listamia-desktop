package com.listamia.app.data

import kotlinx.serialization.Serializable

@Serializable
internal data class NoteChange(
    val day: Long,
    val revision: Long,
    val content: String?,
    val hasAttachments: Boolean = false,
)

@Serializable
internal data class NoteEdit(val day: Long, val base: Long, val content: String?)

@Serializable
internal data class NoteReply(
    val epoch: String,
    val changes: List<NoteChange> = emptyList(),
    val accepted: NoteChange? = null,
    val conflict: NoteChange? = null,
    val busy: Boolean = false,
)
