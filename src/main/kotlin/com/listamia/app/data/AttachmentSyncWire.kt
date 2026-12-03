package com.listamia.app.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
internal data class SharedAttachment(
    val id: String, val owner: String, val name: String, val mime: String, val bytes: Long, val addedAt: Long,
)

@Serializable internal data class AttachmentPacket(val metadata: SharedAttachment, val sha256: String)
@Serializable internal data class AttachmentPage(val epoch: String, val entries: List<SharedAttachment>)
@Serializable internal data class AttachmentReceipt(val status: String)
@Serializable internal data class AttachmentRename(val id: String, val expected: String, val next: String)
@Serializable internal data class AttachmentDeletions(val epoch: String, val retired: List<String>)

internal fun validSharedAttachment(file: SharedAttachment): Boolean =
    validAttachmentId(file.id) && file.bytes in 0..50L * 1024 * 1024 &&
        validAttachmentName(file.name) &&
        '/' in file.mime && file.mime.length <= 200 && file.mime.none(Char::isISOControl) &&
        when {
            file.owner.startsWith("day:") -> file.owner.removePrefix("day:").toLongOrNull()?.let { it in -719162L..2932896L } == true
            file.owner.startsWith("task:") -> validAttachmentId(file.owner.removePrefix("task:"))
            else -> false
        }

internal fun validAttachmentId(id: String): Boolean =
    runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

internal fun validAttachmentName(name: String): Boolean =
    name.isNotBlank() && name.length <= 200 && name.none { it in "/\\" || it.isISOControl() }
