package com.dupclean.studio

import android.content.Context

class FolderExclusionPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("dupclean_exclusions", Context.MODE_PRIVATE)
    private val keyExcluded = "excluded_folders"

    fun getExcludedFolders(): Set<String> {
        return prefs.getStringSet(keyExcluded, emptySet())?.toSet() ?: emptySet()
    }

    fun addFolder(relativePath: String) {
        val normalized = normalizePath(relativePath)
        if (normalized.isEmpty()) return
        val updated = getExcludedFolders().toMutableSet().apply { add(normalized) }
        prefs.edit().putStringSet(keyExcluded, updated).apply()
    }

    fun removeFolder(relativePath: String) {
        val normalized = normalizePath(relativePath)
        val updated = getExcludedFolders().toMutableSet().apply { remove(normalized) }
        prefs.edit().putStringSet(keyExcluded, updated).apply()
    }

    fun isExcluded(relativePath: String): Boolean {
        val target = normalizePath(relativePath)
        return getExcludedFolders().any { excluded ->
            target == excluded || target.startsWith("$excluded/")
        }
    }

    private fun normalizePath(path: String): String {
        return path.trim().trim('/').replace("\", "/")
    }
}
