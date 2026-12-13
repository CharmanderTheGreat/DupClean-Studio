package com.dupclean.studio

import android.content.Context

data class CachedHashes(
    val fullDHash64: Long,
    val centerDHash64: Long
)

class HashCachePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("dupclean_hash_cache_v31", Context.MODE_PRIVATE)

    fun get(id: Long, sizeBytes: Long, dateModifiedSec: Long): CachedHashes? {
        val raw = prefs.getString(id.toString(), null) ?: return null
        val parts = raw.split(":")
        if (parts.size != 4) return null
        val cachedSize = parts[0].toLongOrNull() ?: return null
        val cachedMod = parts[1].toLongOrNull() ?: return null
        if (cachedSize != sizeBytes || cachedMod != dateModifiedSec) return null
        val full = parts[2].toLongOrNull() ?: return null
        val center = parts[3].toLongOrNull() ?: return null
        return CachedHashes(fullDHash64 = full, centerDHash64 = center)
    }

    fun putBatch(entries: Map<Long, String>) {
        if (entries.isEmpty()) return
        val editor = prefs.edit()
        for ((id, serialized) in entries) {
            editor.putString(id.toString(), serialized)
        }
        editor.apply()
    }

    fun serialize(sizeBytes: Long, dateModifiedSec: Long, fullDHash64: Long, centerDHash64: Long): String {
        return "$sizeBytes:$dateModifiedSec:$fullDHash64:$centerDHash64"
    }
}
