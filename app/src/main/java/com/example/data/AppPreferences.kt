package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "rpf_editor_prefs")

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    companion object {
        fun fromKey(raw: String?): ThemeMode = entries.firstOrNull { it.key == raw } ?: DARK
    }
}

data class RecentArchiveRecord(
    val uriString: String,
    val displayName: String,
    val sizeBytes: Long,
    val entryCount: Int,
    val encryptionLabel: String,
    val lastOpenedMs: Long
)

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val autoBackupBeforeSave: Boolean = true,
    val validateBeforeSave: Boolean = true,
    val preserveCompression: Boolean = true,
    val recentArchives: List<RecentArchiveRecord> = emptyList()
)

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_BACKUP = booleanPreferencesKey("auto_backup_before_save")
        val VALIDATE_BEFORE_SAVE = booleanPreferencesKey("validate_before_save")
        val PRESERVE_COMPRESSION = booleanPreferencesKey("preserve_compression")
        val RECENT_ARCHIVES = stringPreferencesKey("recent_archives_json")
    }

    val preferencesFlow: Flow<UserPreferences> = context.appDataStore.data.map { prefs ->
        UserPreferences(
            themeMode = ThemeMode.fromKey(prefs[Keys.THEME_MODE]),
            autoBackupBeforeSave = prefs[Keys.AUTO_BACKUP] ?: true,
            validateBeforeSave = prefs[Keys.VALIDATE_BEFORE_SAVE] ?: true,
            preserveCompression = prefs[Keys.PRESERVE_COMPRESSION] ?: true,
            recentArchives = decodeRecent(prefs[Keys.RECENT_ARCHIVES])
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.appDataStore.edit { it[Keys.THEME_MODE] = mode.key }
    }

    suspend fun setAutoBackup(enabled: Boolean) {
        context.appDataStore.edit { it[Keys.AUTO_BACKUP] = enabled }
    }

    suspend fun setValidateBeforeSave(enabled: Boolean) {
        context.appDataStore.edit { it[Keys.VALIDATE_BEFORE_SAVE] = enabled }
    }

    suspend fun setPreserveCompression(enabled: Boolean) {
        context.appDataStore.edit { it[Keys.PRESERVE_COMPRESSION] = enabled }
    }

    suspend fun recordRecentArchive(record: RecentArchiveRecord) {
        context.appDataStore.edit { prefs ->
            val current = decodeRecent(prefs[Keys.RECENT_ARCHIVES])
                .filterNot { it.uriString == record.uriString }
                .toMutableList()
            current.add(0, record)
            val trimmed = current.take(15)
            prefs[Keys.RECENT_ARCHIVES] = encodeRecent(trimmed)
        }
    }

    suspend fun removeRecentArchive(uriString: String) {
        context.appDataStore.edit { prefs ->
            val updated = decodeRecent(prefs[Keys.RECENT_ARCHIVES])
                .filterNot { it.uriString == uriString }
            prefs[Keys.RECENT_ARCHIVES] = encodeRecent(updated)
        }
    }

    private fun decodeRecent(raw: String?): List<RecentArchiveRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        RecentArchiveRecord(
                            uriString = obj.getString("uri"),
                            displayName = obj.getString("name"),
                            sizeBytes = obj.optLong("size", 0L),
                            entryCount = obj.optInt("entries", 0),
                            encryptionLabel = obj.optString("enc", "Unknown"),
                            lastOpenedMs = obj.optLong("ts", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeRecent(list: List<RecentArchiveRecord>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.displayName)
                    put("size", item.sizeBytes)
                    put("entries", item.entryCount)
                    put("enc", item.encryptionLabel)
                    put("ts", item.lastOpenedMs)
                }
            )
        }
        return arr.toString()
    }
}
