package com.dupclean.studio

import android.content.Context

class FolderExclusionPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("dupclean_folder_exclusions", Context.MODE_PRIVATE)
    private val key = "excluded_folders"

    fun normalizePath(rawPath: String): String {
        return rawPath.trim()
            .replace("\\", "/")
            .trim('/')
    }

    fun getExcludedFolders(): Set<String> {
        return prefs.getStringSet(key, emptySet())?.map { normalizePath(it) }?.toSet() ?: emptySet()
    }

    fun addFolder(path: String) {
        val normalized = normalizePath(path)
        if (normalized.isEmpty()) return
        val updated = getExcludedFolders().toMutableSet().apply { add(normalized) }
        prefs.edit().putStringSet(key, updated).apply()
    }

    fun removeFolder(path: String) {
        val normalized = normalizePath(path)
        val updated = getExcludedFolders().toMutableSet().apply { remove(normalized) }
        prefs.edit().putStringSet(key, updated).apply()
    }

    fun isExcluded(relativePath: String): Boolean {
        val normalizedTarget = normalizePath(relativePath).lowercase()
        if (normalizedTarget.isEmpty()) return false
        return getExcludedFolders().any { excluded ->
            val normEx = excluded.lowercase()
            normalizedTarget == normEx || normalizedTarget.startsWith("$normEx/")
        }
    }
}
