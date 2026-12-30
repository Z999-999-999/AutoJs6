package com.yuyan.imemodule.manager

import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Xml
import androidx.preference.PreferenceManager
import com.yuyan.imemodule.BuildConfig
import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.database.DataBaseKT
import com.yuyan.imemodule.database.entry.Clipboard
import com.yuyan.imemodule.database.entry.SideSymbol
import com.yuyan.imemodule.database.entry.SkbFun
import com.yuyan.imemodule.database.entry.UsedSymbol
import com.yuyan.imemodule.service.InputDispatcher
import com.yuyan.imemodule.utils.errorRuntime
import com.yuyan.imemodule.utils.extract
import com.yuyan.imemodule.utils.versionCodeCompat
import com.yuyan.imemodule.utils.withTempDir
import com.yuyan.inputmethod.PhraseStore
import com.yuyan.inputmethod.RimeEngine
import com.yuyan.inputmethod.core.Rime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDataBackupManager {

    private const val FORMAT_VERSION = 2
    private const val LEGACY_FORMAT_VERSION = 1
    private const val PHRASE_FILE_NAME = "yuyan_phrases.txt"

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    enum class BackupModule(val id: String, val labelRes: Int) {
        SETTINGS("settings", R.string.backup_module_settings),
        PHRASES("phrases", R.string.backup_module_phrases),
        USER_DICT("user_dict", R.string.backup_module_user_dict),
        KEYBOARD_LAYOUT("keyboard_layout", R.string.backup_module_keyboard_layout),
        THEMES("themes", R.string.backup_module_themes),
        CLIPBOARD("clipboard", R.string.backup_module_clipboard);

        companion object {
            fun fromId(id: String): BackupModule? = entries.find { it.id == id }

            val defaultExport: Set<BackupModule> =
                setOf(SETTINGS, PHRASES, USER_DICT, KEYBOARD_LAYOUT, THEMES)

            val defaultImport: Set<BackupModule> =
                setOf(SETTINGS, PHRASES, USER_DICT, KEYBOARD_LAYOUT, THEMES)
        }
    }

    enum class ImportMode {
        MERGE,
        OVERWRITE,
    }

    @Serializable
    data class Metadata(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val exportTime: Long,
        val formatVersion: Int? = null,
        val modules: List<String> = emptyList(),
    )

    data class BackupInfo(
        val metadata: Metadata,
        val legacy: Boolean,
        val modules: Map<BackupModule, Int>,
    )

    private data class SettingValue(
        val type: String,
        val value: JsonElement,
    )

    @Serializable
    data class BackupPhrase(
        val codes: List<String>,
        val content: String,
        val keep: Boolean,
        val updatedAt: Long,
    )

    @Serializable
    data class PhrasesBackup(val entries: List<BackupPhrase>)

    @Serializable
    data class ClipboardEntry(val content: String, val isKeep: Int, val time: Long)

    @Serializable
    data class ClipboardBackup(val entries: List<ClipboardEntry>)

    @Serializable
    data class SkbFunEntry(val name: String, val isKeep: Int, val position: Int)

    @Serializable
    data class SideSymbolEntry(val symbolKey: String, val symbolValue: String, val type: String)

    @Serializable
    data class UsedSymbolEntry(val symbol: String, val type: String, val time: Long)

    @Serializable
    data class KeyboardLayoutBackup(
        val menu: List<SkbFunEntry> = emptyList(),
        val sideSymbols: List<SideSymbolEntry> = emptyList(),
        val usedSymbols: List<UsedSymbolEntry> = emptyList(),
    )

    // 内部版本水位、隐私档位与迁移标记由本机状态决定，不随备份迁移
    private val excludedSettingKeys = setOf(
        "rime_dict_data_version",
        // 已移除功能的旧偏好键：不随备份迁移，避免旧备份把死键写回来
        "handwriting_model_version",
        "hand_writing_width",
        "hand_writing_speed",
        "privacy_policy_sure",
        "privacy_mode",
        "clipboard_suggest_shown_time",
        "key_press_feedback_keys_migrated",
        "key_press_sound_volume",
        "key_press_vibration_amplitude",
        "candidate_text_size_migrated_v2",
    )

    private val externalDir: File
        get() = Launcher.instance.context.getExternalFilesDir(null)!!

    private val themeDir: File
        get() = File(externalDir, "theme")

    private val rimeDir: File
        get() = File(CustomConstant.RIME_DICT_PATH)

    private fun defaultPrefs(): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(Launcher.instance.context)

    private fun ensureEngineStarted() {
        runCatching { RimeEngine.init() }
    }

    private inline fun writeZipEntry(zip: ZipOutputStream, name: String, write: (ZipOutputStream) -> Unit) {
        zip.putNextEntry(ZipEntry(name))
        write(zip)
        zip.closeEntry()
    }

    private inline fun <reified T> writeJsonEntry(zip: ZipOutputStream, name: String, value: T) {
        writeZipEntry(zip, name) { zip.write(json.encodeToString(value).toByteArray()) }
    }

    private inline fun <reified T> readJsonFile(file: File): T? =
        if (file.isFile) runCatching { json.decodeFromString<T>(file.readText()) }.getOrNull() else null

    private fun readJsonObject(file: File): JsonObject? =
        if (file.isFile) runCatching { json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() else null

    fun export(
        dest: OutputStream,
        modules: Set<BackupModule>,
        timestamp: Long = System.currentTimeMillis(),
    ): Result<Unit> = runCatching {
        ZipOutputStream(dest.buffered()).use { zipStream ->
            if (BackupModule.SETTINGS in modules) {
                writeJsonEntry(zipStream, "settings.json", collectSettings())
            }
            if (BackupModule.PHRASES in modules) {
                ensureEngineStarted()
                val entries = PhraseStore.list().map {
                    BackupPhrase(it.codes, it.content, it.keep, it.updatedAt)
                }
                writeJsonEntry(zipStream, "phrases.json", PhrasesBackup(entries))
            }
            if (BackupModule.KEYBOARD_LAYOUT in modules) {
                writeJsonEntry(zipStream, "keyboard_layout.json", collectKeyboardLayout())
            }
            if (BackupModule.CLIPBOARD in modules) {
                val entries = DataBaseKT.instance.clipboardDao().getAll()
                    .map { ClipboardEntry(it.content, it.isKeep, it.time) }
                writeJsonEntry(zipStream, "clipboard.json", ClipboardBackup(entries))
            }
            if (BackupModule.THEMES in modules) {
                writeDirectoryEntries(zipStream, themeDir, "themes/theme")
            }
            if (BackupModule.USER_DICT in modules) {
                ensureEngineStarted()
                runCatching { RimeEngine.destroy() }
                try {
                    writeUserDictEntries(zipStream)
                } finally {
                    runCatching { InputDispatcher.resetIme() }
                }
            }
            val pkgInfo = Launcher.instance.context.packageManager
                .getPackageInfo(Launcher.instance.context.packageName, 0)
            val metadata = Metadata(
                pkgInfo.packageName,
                pkgInfo.versionCodeCompat,
                BuildConfig.versionName,
                timestamp,
                FORMAT_VERSION,
                BackupModule.entries.filter { it in modules }.map { it.id }
            )
            writeJsonEntry(zipStream, "metadata.json", metadata)
        }
    }

    fun inspect(src: InputStream): Result<BackupInfo> = runCatching {
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                val metadataFile = zipStream.extract(tempDir).find { it.name == "metadata.json" }
                    ?: errorRuntime(R.string.exception_user_data_metadata)
                val metadata = json.decodeFromString<Metadata>(metadataFile.readText())
                val legacy = (metadata.formatVersion ?: LEGACY_FORMAT_VERSION) < FORMAT_VERSION
                val modules = if (legacy) legacyCounts(tempDir) else modernCounts(tempDir, metadata)
                BackupInfo(metadata, legacy, modules)
            }
        }
    }

    fun import(
        src: InputStream,
        modules: Set<BackupModule>,
        mode: ImportMode,
    ): Result<Metadata> = runCatching {
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                val metadataFile = zipStream.extract(tempDir).find { it.name == "metadata.json" }
                    ?: errorRuntime(R.string.exception_user_data_metadata)
                val metadata = json.decodeFromString<Metadata>(metadataFile.readText())
                val legacy = (metadata.formatVersion ?: LEGACY_FORMAT_VERSION) < FORMAT_VERSION
                if (legacy) {
                    importLegacy(tempDir, modules, mode)
                } else {
                    importModern(tempDir, modules, mode, metadata)
                }
                metadata
            }
        }
    }

    private fun importModern(
        tempDir: File,
        modules: Set<BackupModule>,
        mode: ImportMode,
        metadata: Metadata,
    ) {
        val available = metadata.modules.mapNotNull(BackupModule::fromId).toSet()
        val selected = modules intersect available
        if (BackupModule.SETTINGS in selected) {
            val settings = readJsonObject(File(tempDir, "settings.json"))
            if (settings != null) applySettings(settings)
        }
        if (BackupModule.CLIPBOARD in selected) {
            val backup = readJsonFile<ClipboardBackup>(File(tempDir, "clipboard.json"))
            if (backup != null) importClipboard(backup.entries, mode)
        }
        if (BackupModule.KEYBOARD_LAYOUT in selected) {
            val backup = readJsonFile<KeyboardLayoutBackup>(File(tempDir, "keyboard_layout.json"))
            if (backup != null) importKeyboardLayout(backup, mode)
        }
        if (BackupModule.THEMES in selected) {
            restoreThemeDir(File(tempDir, "themes/theme"), mode)
        }
        if (BackupModule.PHRASES in selected) {
            val backup = readJsonFile<PhrasesBackup>(File(tempDir, "phrases.json"))
            if (backup != null) importPhrases(backup.entries, mode)
        }
        if (BackupModule.USER_DICT in selected) {
            restoreUserDict(File(tempDir, "user_dict/rime"), mode, requireUserDbInPath = false)
        }
    }

    private fun importLegacy(
        tempDir: File,
        modules: Set<BackupModule>,
        mode: ImportMode,
    ) {
        val prefsXml = findLegacyPrefsXml(tempDir)
        val dbFile = File(tempDir, "databases/ime_db")
        val legacyDb = if (dbFile.isFile) readLegacyDb(dbFile) else null

        if (BackupModule.SETTINGS in modules && prefsXml != null) {
            applySettings(parseLegacyPrefsXml(prefsXml))
        }
        if (BackupModule.CLIPBOARD in modules && legacyDb != null && legacyDb.clipboard.isNotEmpty()) {
            importClipboard(
                legacyDb.clipboard.map { ClipboardEntry(it.content, it.isKeep, it.time) },
                mode
            )
        }
        if (BackupModule.KEYBOARD_LAYOUT in modules && legacyDb != null) {
            val layout = KeyboardLayoutBackup(
                menu = legacyDb.menu.map { SkbFunEntry(it.name, it.isKeep, it.position) },
                sideSymbols = legacyDb.sideSymbols.map {
                    SideSymbolEntry(it.symbolKey, it.symbolValue, it.type)
                },
                usedSymbols = legacyDb.usedSymbols.map { UsedSymbolEntry(it.symbol, it.type, it.time) },
            )
            if (layout.menu.isNotEmpty() || layout.sideSymbols.isNotEmpty() || layout.usedSymbols.isNotEmpty()) {
                importKeyboardLayout(layout, mode)
            }
        }
        if (BackupModule.PHRASES in modules) {
            val entries = mutableListOf<BackupPhrase>()
            entries += parseLegacyPhrasesFile(File(tempDir, "external/rime/$PHRASE_FILE_NAME"))
            legacyDb?.phrases?.let { entries += it }
            val distinct = entries.distinctBy { it.content }
            if (distinct.isNotEmpty()) importPhrases(distinct, mode)
        }
        if (BackupModule.THEMES in modules) {
            restoreThemeDir(File(tempDir, "external/theme"), mode)
        }
        if (BackupModule.USER_DICT in modules) {
            val legacyRimeDir = File(tempDir, "external/rime")
            if (legacyRimeDir.isDirectory) {
                restoreUserDict(legacyRimeDir, mode, requireUserDbInPath = true)
            }
        }
    }

    private fun settingValue(raw: Any?): SettingValue? = when (raw) {
        is Boolean -> SettingValue("boolean", JsonPrimitive(raw))
        is Int -> SettingValue("int", JsonPrimitive(raw))
        is Long -> SettingValue("long", JsonPrimitive(raw))
        is Float -> SettingValue("float", JsonPrimitive(raw))
        is String -> SettingValue("string", JsonPrimitive(raw))
        is Set<*> -> SettingValue(
            "string_set",
            JsonArray(raw.mapNotNull { (it as? String)?.let(::JsonPrimitive) })
        )
        else -> null
    }

    private fun collectSettings(): JsonObject {
        val result = linkedMapOf<String, JsonElement>()
        for ((key, value) in defaultPrefs().all) {
            if (key in excludedSettingKeys) continue
            val encoded = settingValue(value) ?: continue
            result[key] = buildJsonObject {
                put("type", encoded.type)
                put("value", encoded.value)
            }
        }
        return JsonObject(result)
    }

    private fun applySettings(settings: JsonObject): Int {
        val prefs = defaultPrefs()
        val editor = prefs.edit()
        var count = 0
        for ((key, element) in settings) {
            if (key in excludedSettingKeys) continue
            val item = element as? JsonObject ?: continue
            val type = (item["type"] as? JsonPrimitive)?.contentOrNull ?: continue
            val value = item["value"] ?: continue
            if (applySettingValue(editor, key, type, value)) {
                count++
            }
        }
        if (count > 0) editor.commit()
        return count
    }

    private fun applySettingValue(
        editor: SharedPreferences.Editor,
        key: String,
        type: String,
        value: JsonElement,
    ): Boolean {
        val primitive = value as? JsonPrimitive
        return when (type) {
            "boolean" -> primitive?.booleanOrNull?.let { editor.putBoolean(key, it); true } ?: false
            "int" -> primitive?.intOrNull?.let { editor.putInt(key, it); true } ?: false
            "long" -> primitive?.longOrNull?.let { editor.putLong(key, it); true } ?: false
            "float" -> (primitive?.contentOrNull?.toFloatOrNull())?.let { editor.putFloat(key, it); true } ?: false
            "string" -> primitive?.contentOrNull?.let { editor.putString(key, it); true } ?: false
            "string_set" -> {
                val array = value as? JsonArray ?: return false
                val set = array.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
                editor.putStringSet(key, set)
                true
            }
            else -> false
        }
    }

    private fun findLegacyPrefsXml(extractedDir: File): File? {
        val dir = File(extractedDir, "shared_prefs").takeIf { it.isDirectory } ?: return null
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith("_preferences.xml") }
            ?: return null
        val preferred = "${Launcher.instance.context.packageName}_preferences.xml"
        return files.find { it.name == preferred } ?: files.firstOrNull()
    }

    private fun parseLegacyPrefsXml(file: File): JsonObject {
        val result = linkedMapOf<String, JsonObject>()
        FileInputStream(file).use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "utf-8")
            var setName: String? = null
            var currentStringName: String? = null
            val setValues = mutableListOf<String>()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.orEmpty()
                        val name = parser.getAttributeValue(null, "name")
                        when (tag) {
                            "set" -> {
                                setName = name
                                currentStringName = null
                                setValues.clear()
                            }
                            "string" -> {
                                if (setName == null && name != null) {
                                    result[name] = settingJson("string", JsonPrimitive(""))
                                    currentStringName = name
                                }
                            }
                            "boolean" -> {
                                val value = parser.getAttributeValue(null, "value")?.toBooleanStrictOrNull()
                                if (name != null && value != null) {
                                    result[name] = settingJson("boolean", JsonPrimitive(value))
                                }
                            }
                            "int" -> {
                                val value = parser.getAttributeValue(null, "value")?.toIntOrNull()
                                if (name != null && value != null) {
                                    result[name] = settingJson("int", JsonPrimitive(value))
                                }
                            }
                            "long" -> {
                                val value = parser.getAttributeValue(null, "value")?.toLongOrNull()
                                if (name != null && value != null) {
                                    result[name] = settingJson("long", JsonPrimitive(value))
                                }
                            }
                            "float" -> {
                                val value = parser.getAttributeValue(null, "value")?.toFloatOrNull()
                                if (name != null && value != null) {
                                    result[name] = settingJson("float", JsonPrimitive(value))
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = parser.text.orEmpty()
                        if (setName != null) {
                            setValues.add(text)
                        } else {
                            val name = currentStringName
                            if (name != null) {
                                result[name] = settingJson("string", JsonPrimitive(text))
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "string" -> currentStringName = null
                            "set" -> {
                                val setKey = setName
                                if (setKey != null) {
                                    result[setKey] = settingJson(
                                        "string_set",
                                        JsonArray(setValues.map(::JsonPrimitive))
                                    )
                                    setName = null
                                    setValues.clear()
                                }
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return JsonObject(result)
    }

    private fun settingJson(type: String, value: JsonElement): JsonObject = buildJsonObject {
        put("type", type)
        put("value", value)
    }

    private fun importPhrases(entries: List<BackupPhrase>, mode: ImportMode): Int {
        if (entries.isEmpty()) return 0
        ensureEngineStarted()
        if (mode == ImportMode.OVERWRITE) runCatching { Rime.clearPhrases() }
        val existing = if (mode == ImportMode.MERGE) {
            PhraseStore.list().mapTo(mutableSetOf()) { it.content }
        } else {
            emptySet()
        }
        var imported = 0
        for (entry in entries) {
            if (entry.content.isEmpty() || entry.codes.isEmpty()) continue
            if (entry.content in existing) continue
            val csv = entry.codes.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
            if (csv.isEmpty()) continue
            if (runCatching { Rime.addPhrase(csv, entry.content, entry.keep) }.getOrDefault(false)) {
                imported++
            }
        }
        return imported
    }

    private fun parseLegacyPhrasesFile(file: File): List<BackupPhrase> {
        if (!file.isFile) return emptyList()
        val result = mutableListOf<BackupPhrase>()
        for (line in file.readLines()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val fields = trimmed.split('\t')
            if (fields.size < 4) continue
            val codes = fields[0].split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val keep = fields[1].trim() == "1"
            val updatedAt = fields[2].trim().toLongOrNull() ?: 0L
            val content = unescapePhraseField(fields[3])
            if (codes.isNotEmpty() && content.isNotEmpty()) {
                result += BackupPhrase(codes, content, keep, updatedAt)
            }
        }
        return result
    }

    private fun unescapePhraseField(value: String): String {
        if ('\\' !in value) return value
        val builder = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val current = value[index]
            if (current != '\\' || index + 1 >= value.length) {
                builder.append(current)
                index++
                continue
            }
            when (val next = value[++index]) {
                't' -> builder.append('\t')
                'n' -> builder.append('\n')
                'r' -> builder.append('\r')
                '\\' -> builder.append('\\')
                else -> builder.append('\\').append(next)
            }
            index++
        }
        return builder.toString()
    }

    private fun importClipboard(entries: List<ClipboardEntry>, mode: ImportMode): Int {
        if (entries.isEmpty()) return 0
        val dao = DataBaseKT.instance.clipboardDao()
        if (mode == ImportMode.OVERWRITE) dao.deleteAll()
        val rows = entries.map { Clipboard(it.content, it.isKeep, it.time) }
        dao.insertAll(rows)
        return rows.size
    }

    private fun collectKeyboardLayout(): KeyboardLayoutBackup {
        val db = DataBaseKT.instance
        return KeyboardLayoutBackup(
            menu = (db.skbFunDao().getALlBarMenu() + db.skbFunDao().getAllMenu())
                .map { SkbFunEntry(it.name, it.isKeep, it.position) },
            sideSymbols = (db.sideSymbolDao().getAllSideSymbolPinyin() + db.sideSymbolDao().getAllSideSymbolNumber())
                .map { SideSymbolEntry(it.symbolKey, it.symbolValue, it.type) },
            usedSymbols = (db.usedSymbolDao().getAllUsedSymbol() + db.usedSymbolDao().getAllSymbolEmoji())
                .map { UsedSymbolEntry(it.symbol, it.type, it.time) },
        )
    }

    private fun importKeyboardLayout(backup: KeyboardLayoutBackup, mode: ImportMode): Int {
        val db = DataBaseKT.instance
        var count = 0
        if (backup.menu.isNotEmpty()) {
            if (mode == ImportMode.OVERWRITE) db.skbFunDao().deleteAll()
            val rows = backup.menu.map { SkbFun(it.name, it.isKeep, it.position) }
            db.skbFunDao().insertAll(rows)
            SkbMenuOrderManager.invalidate()
            count += rows.size
        }
        if (backup.sideSymbols.isNotEmpty()) {
            if (mode == ImportMode.OVERWRITE) {
                db.sideSymbolDao().deleteAll("pinyin")
                db.sideSymbolDao().deleteAll("number")
            }
            val rows = backup.sideSymbols.map { SideSymbol(it.symbolKey, it.symbolValue, it.type) }
            db.sideSymbolDao().insertAll(rows)
            count += rows.size
        }
        if (backup.usedSymbols.isNotEmpty()) {
            if (mode == ImportMode.OVERWRITE) {
                db.openHelper.writableDatabase.execSQL("DELETE FROM usedSymbol")
            }
            val rows = backup.usedSymbols.map { UsedSymbol(it.symbol, it.type, it.time) }
            db.usedSymbolDao().insertAll(rows)
            count += rows.size
        }
        return count
    }

    private data class LegacyDbData(
        val clipboard: List<Clipboard> = emptyList(),
        val menu: List<SkbFun> = emptyList(),
        val sideSymbols: List<SideSymbol> = emptyList(),
        val usedSymbols: List<UsedSymbol> = emptyList(),
        val phrases: List<BackupPhrase> = emptyList(),
    )

    private fun queryLegacyRows(db: SQLiteDatabase, sql: String, block: (Cursor) -> Unit) {
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) block(cursor)
            }
        } catch (_: Exception) {
        }
    }

    private fun readLegacyDb(file: File): LegacyDbData {
        val db = runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        }.getOrElse {
            runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
            }.getOrNull() ?: return LegacyDbData()
        }
        try {
            val clipboard = mutableListOf<Clipboard>()
            queryLegacyRows(db, "SELECT content, isKeep, time FROM clipboard") { c ->
                clipboard += Clipboard(c.getString(0), c.getInt(1), c.getLong(2))
            }
            val menu = mutableListOf<SkbFun>()
            queryLegacyRows(db, "SELECT name, isKeep, position FROM skbfun") { c ->
                menu += SkbFun(c.getString(0), c.getInt(1), c.getInt(2))
            }
            val sideSymbols = mutableListOf<SideSymbol>()
            queryLegacyRows(db, "SELECT symbolKey, symbolValue, type FROM side_symbol") { c ->
                sideSymbols += SideSymbol(c.getString(0), c.getString(1), c.getString(2))
            }
            val usedSymbols = mutableListOf<UsedSymbol>()
            queryLegacyRows(db, "SELECT symbol, type, time FROM usedSymbol") { c ->
                usedSymbols += UsedSymbol(c.getString(0), c.getString(1), c.getLong(2))
            }
            val phrases = mutableListOf<BackupPhrase>()
            queryLegacyRows(db, "SELECT content, isKeep, qwerty, t9, time FROM phrase") { c ->
                val content = c.getString(0)
                val code = c.getString(2).ifBlank { c.getString(3) }.trim()
                if (content.isNotEmpty() && code.isNotEmpty()) {
                    phrases += BackupPhrase(listOf(code), content, c.getInt(1) == 1, c.getLong(4))
                }
            }
            return LegacyDbData(clipboard, menu, sideSymbols, usedSymbols, phrases)
        } finally {
            runCatching { db.close() }
        }
    }

    private fun writeDirectoryEntries(zip: ZipOutputStream, root: File, destPrefix: String): Int {
        if (!root.isDirectory) return 0
        var count = 0
        for (file in root.walkTopDown().filter { it.isFile }) {
            val rel = file.relativeTo(root).path
            writeZipEntry(zip, "$destPrefix/$rel") { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            count++
        }
        return count
    }

    private fun restoreThemeDir(srcRoot: File, mode: ImportMode): Int {
        if (!srcRoot.isDirectory) return 0
        val files = srcRoot.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(srcRoot).path to it }.toList()
        if (files.isEmpty()) return 0
        val destRoot = themeDir.also { it.mkdirs() }
        if (mode == ImportMode.OVERWRITE) {
            destRoot.listFiles()?.forEach { it.deleteRecursively() }
        }
        val canonicalDest = destRoot.canonicalPath + File.separator
        var count = 0
        for ((rel, file) in files) {
            val target = File(destRoot, rel)
            if (!target.canonicalPath.startsWith(canonicalDest)) continue
            if (mode == ImportMode.MERGE && target.exists()) continue
            target.parentFile?.mkdirs()
            file.copyTo(target, overwrite = true)
            count++
        }
        return count
    }

    private fun collectUserDictFiles(
        root: File,
        requireUserDbInPath: Boolean,
    ): List<Pair<String, File>> {
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown().filter { it.isFile }.mapNotNull { file ->
            val rel = file.relativeTo(root).path
            if (requireUserDbInPath && ".userdb" !in rel) null else rel to file
        }.toList()
    }

    private fun userDictUnits(files: List<Pair<String, File>>): Map<String, List<Pair<String, File>>> =
        files.groupBy { (rel, _) ->
            rel.substringBefore('/').takeIf { ".userdb" in it } ?: rel
        }

    private fun writeUserDictEntries(zip: ZipOutputStream): Int {
        val files = collectUserDictFiles(rimeDir, requireUserDbInPath = true)
        for ((rel, file) in files) {
            writeZipEntry(zip, "user_dict/rime/$rel") { out ->
                file.inputStream().use { it.copyTo(out) }
            }
        }
        return userDictUnits(files).size
    }

    private fun restoreUserDict(srcRoot: File, mode: ImportMode, requireUserDbInPath: Boolean): Int {
        val files = collectUserDictFiles(srcRoot, requireUserDbInPath)
        if (files.isEmpty()) return 0
        val destRoot = rimeDir.also { it.mkdirs() }
        val canonicalDest = destRoot.canonicalPath + File.separator
        val units = userDictUnits(files)
        ensureEngineStarted()
        runCatching { RimeEngine.destroy() }
        try {
            if (mode == ImportMode.OVERWRITE) deleteUserDbEntries(destRoot)
            var count = 0
            for ((unit, group) in units) {
                val destUnit = File(destRoot, unit)
                val canonicalUnit = destUnit.canonicalPath
                if (!canonicalUnit.startsWith(canonicalDest) &&
                    canonicalUnit != destRoot.canonicalPath
                ) continue
                if (destRoot.canonicalPath == canonicalUnit) continue
                if (destUnit.exists()) destUnit.deleteRecursively()
                for ((rel, file) in group) {
                    val target = File(destRoot, rel)
                    if (!target.canonicalPath.startsWith(canonicalDest)) continue
                    target.parentFile?.mkdirs()
                    file.copyTo(target, overwrite = true)
                }
                count++
            }
            return count
        } finally {
            runCatching { InputDispatcher.resetIme() }
        }
    }

    private fun deleteUserDbEntries(dir: File) {
        dir.listFiles()?.forEach { child ->
            if (".userdb" in child.name) {
                child.deleteRecursively()
            } else if (child.isDirectory && child.name != "build" && child.name != "opencc") {
                deleteUserDbEntries(child)
            }
        }
    }

    private fun modernCounts(tempDir: File, metadata: Metadata): Map<BackupModule, Int> {
        val result = linkedMapOf<BackupModule, Int>()
        for (id in metadata.modules) {
            val module = BackupModule.fromId(id) ?: continue
            result[module] = when (module) {
                BackupModule.SETTINGS -> readJsonObject(File(tempDir, "settings.json"))?.size ?: 0
                BackupModule.PHRASES ->
                    readJsonFile<PhrasesBackup>(File(tempDir, "phrases.json"))?.entries?.size ?: 0
                BackupModule.USER_DICT -> userDictUnits(
                    collectUserDictFiles(File(tempDir, "user_dict/rime"), requireUserDbInPath = false)
                ).size
                BackupModule.THEMES -> countThemeEntries(File(tempDir, "themes/theme"))
                BackupModule.KEYBOARD_LAYOUT ->
                    readJsonFile<KeyboardLayoutBackup>(File(tempDir, "keyboard_layout.json"))?.let {
                        it.menu.size + it.sideSymbols.size + it.usedSymbols.size
                    } ?: 0
                BackupModule.CLIPBOARD ->
                    readJsonFile<ClipboardBackup>(File(tempDir, "clipboard.json"))?.entries?.size ?: 0
            }
        }
        return result
    }

    private fun legacyCounts(tempDir: File): Map<BackupModule, Int> {
        val result = linkedMapOf<BackupModule, Int>()
        val prefsXml = findLegacyPrefsXml(tempDir)
        if (prefsXml != null) {
            val settings = parseLegacyPrefsXml(prefsXml)
            if (settings.isNotEmpty()) result[BackupModule.SETTINGS] = settings.size
        }
        val dbFile = File(tempDir, "databases/ime_db")
        val legacyDb = if (dbFile.isFile) readLegacyDb(dbFile) else null
        if (legacyDb != null) {
            if (legacyDb.clipboard.isNotEmpty()) {
                result[BackupModule.CLIPBOARD] = legacyDb.clipboard.size
            }
            val layoutCount = legacyDb.menu.size + legacyDb.sideSymbols.size + legacyDb.usedSymbols.size
            if (layoutCount > 0) result[BackupModule.KEYBOARD_LAYOUT] = layoutCount
        }
        val phraseCount = parseLegacyPhrasesFile(File(tempDir, "external/rime/$PHRASE_FILE_NAME")).size +
            (legacyDb?.phrases?.size ?: 0)
        if (phraseCount > 0) result[BackupModule.PHRASES] = phraseCount
        val userDictCount = userDictUnits(
            collectUserDictFiles(File(tempDir, "external/rime"), requireUserDbInPath = true)
        ).size
        if (userDictCount > 0) result[BackupModule.USER_DICT] = userDictCount
        val themeCount = countThemeEntries(File(tempDir, "external/theme"))
        if (themeCount > 0) result[BackupModule.THEMES] = themeCount
        return result
    }

    private fun countThemeEntries(dir: File): Int {
        if (!dir.isDirectory) return 0
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        return files.count { it.name.endsWith(".json") }.takeIf { it > 0 } ?: files.size
    }
}
