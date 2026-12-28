package dev.kestrel.datatools.files

import dev.kestrel.agent.port.FileType

/** What a file is by its name's extension: its [word] in a listing, and the type that `list_files` finds it by. */
enum class FileKind(val word: String, val type: FileType?, vararg val extensions: String) {
    IMAGE("image", FileType.IMAGES, "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "svg", "dng", "avif"),
    VIDEO("video", FileType.VIDEOS, "mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts"),
    AUDIO("audio", FileType.AUDIO, "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "amr", "mid"),
    DOCUMENT(
        "document", FileType.DOCUMENTS, "pdf", "txt", "md", "csv", "rtf", "html", "htm", "epub", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
    ),
    APK("APK", FileType.APKS, "apk"),
    OTHER("file", null),
    ;

    companion object {
        private val BY_EXTENSION = entries.flatMap { kind -> kind.extensions.map { it to kind } }.toMap()

        fun of(name: String): FileKind = BY_EXTENSION[name.substringAfterLast('.', "").lowercase()] ?: OTHER
    }
}
