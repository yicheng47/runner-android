package com.wycstudios.runner.android.models.companion

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val UPLOAD_FEATURE: String = "upload"
const val TERMINAL_PASTE_UPLOADS_FEATURE: String = "terminalPasteUploads"
const val POST_FEATURE: String = "post"
const val POST_ATTACHMENTS_FEATURE: String = "postAttachments"
const val DEFAULT_ATTACHMENT_MAX_BYTES: Int = 65_536

fun Collection<String>.canPastePhotos(): Boolean =
    UPLOAD_FEATURE in this && TERMINAL_PASTE_UPLOADS_FEATURE in this

fun Collection<String>.canPostPhotos(): Boolean =
    POST_FEATURE in this && UPLOAD_FEATURE in this && POST_ATTACHMENTS_FEATURE in this

fun Collection<String>.canReadPhotos(): Boolean =
    POST_ATTACHMENTS_FEATURE in this

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class UploadStartRequest(
    val id: Long,
    val name: String,
    val size: Long,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val mediaType: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val terminalSession: String? = null,
) {
    override fun toString(): String =
        "UploadStartRequest(id=$id, size=$size, mediaType=$mediaType, bound=${terminalSession != null}, [redacted])"
}

@Serializable
data class UploadStartResult(
    val uploadId: String,
    val chunkSize: Long,
)

@Serializable
data class UploadChunkRequest(
    val id: Long,
    val uploadId: String,
    val offset: Long,
    val data: TerminalBytes,
) {
    override fun toString(): String =
        "UploadChunkRequest(id=$id, uploadId=$uploadId, offset=$offset, bytes=${data.bytes.size})"
}

@Serializable
data class UploadCancelRequest(
    val id: Long,
    val uploadId: String,
)

@Serializable
data class TerminalPasteUploadsRequest(
    val id: Long,
    val session: String,
    val uploads: List<String>,
)

@Serializable
data class TerminalPasteUploadsResult(
    val count: Int,
)

@Serializable
enum class AttachmentVariant {
    @SerialName("thumbnail")
    Thumbnail,

    @SerialName("original")
    Original,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AttachmentFetchRequest(
    val id: Long,
    val mission: String,
    val eventId: String,
    val index: Int,
    val variant: AttachmentVariant,
    val offset: Long,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val maxBytes: Int? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AttachmentFetchResult(
    val totalBytes: Long,
    val offset: Long,
    val data: TerminalBytes,
    val eof: Boolean,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val mediaType: String? = null,
) {
    override fun toString(): String =
        "AttachmentFetchResult(totalBytes=$totalBytes, offset=$offset, bytes=${data.bytes.size}, eof=$eof, mediaType=$mediaType)"
}

@Serializable(with = AttachmentKindSerializer::class)
sealed interface AttachmentKind {
    val wireValue: String

    data object Image : AttachmentKind { override val wireValue = "image" }
    data object File : AttachmentKind { override val wireValue = "file" }
    data class Unrecognized(override val wireValue: String) : AttachmentKind
}

internal object AttachmentKindSerializer : WireEnumSerializer<AttachmentKind>(
    serialName = "AttachmentKind",
    known = listOf(AttachmentKind.Image, AttachmentKind.File).associateBy { it.wireValue },
    toWire = { it.wireValue },
    unrecognized = { AttachmentKind.Unrecognized(it) },
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FeedAttachment(
    val index: Int,
    val kind: AttachmentKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val name: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val bytes: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val mediaType: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val width: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val height: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val missing: Boolean? = null,
) {
    val isMissing: Boolean
        get() = missing == true
}
