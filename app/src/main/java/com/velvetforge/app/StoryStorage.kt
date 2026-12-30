package com.velvetforge.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import java.io.File

data class SavedStory(
    val fileName: String,
    val title: String,
    val preview: String,
    val content: String,
    val updatedAt: Long
)

class StoryStorage(context: Context) {

    private val storiesDir = File(context.filesDir, "velvet_stories").apply {
        if (!exists()) mkdirs()
        val noMedia = File(this, ".nomedia")
        if (!noMedia.exists()) noMedia.createNewFile()
    }

    fun saveStory(title: String, content: String): String {
        val safeName = title.trim()
            .ifBlank { "Untitled_${System.currentTimeMillis()}" }
            .replace(Regex("[^a-zA-Z0-9_\\- ]"), "")
            .take(50)
            .ifBlank { "Story_${System.currentTimeMillis()}" }
        val fileName = "$safeName.txt"
        File(storiesDir, fileName).writeText(content)
        return fileName
    }

    fun listStories(): List<SavedStory> {
        return storiesDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val text = runCatching { file.readText() }.getOrDefault("")
                SavedStory(
                    fileName = file.name,
                    title = file.nameWithoutExtension,
                    preview = text.replace("\n", " ").take(120),
                    content = text,
                    updatedAt = file.lastModified()
                )
            } ?: emptyList()
    }

    fun deleteStory(fileName: String) {
        File(storiesDir, fileName).delete()
    }

    fun exportToUri(resolver: ContentResolver, uri: Uri, content: String): Boolean {
        return runCatching {
            resolver.openOutputStream(uri)?.use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
    }
}
