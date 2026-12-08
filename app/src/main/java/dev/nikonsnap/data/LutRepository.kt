package dev.nikonsnap.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.nikonsnap.transfer.CubeLut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID

enum class LutCategory(val label: String) {
    OFFICIAL("尼康 / RED 官方"),
    ORIGINAL("NikonSnap 自研"),
    CUSTOM("自定义 .cube"),
}

data class LutPreset(
    val id: String,
    val name: String,
    val shortTag: String,
    val subtitle: String,
    val isBuiltIn: Boolean,
    val category: LutCategory = LutCategory.CUSTOM,
    val assetPath: String = "",
    val customFileName: String = "",
    val gridSize: Int = CubeLut.STANDARD_SIZE,
)

/**
 * Manages the 10 bundled 3D LUTs (5 official Nikon/RED + 5 NikonSnap originals)
 * plus user-imported custom `.cube` files persisted in app-private storage as `.nlut` tables.
 */
class LutRepository(private val appContext: Context) {

    private val customDir = File(appContext.filesDir, "custom_luts")
    private val manifestFile = File(customDir, "manifest.json")
    private val cacheLock = Any()
    private val cache = HashMap<String, CubeLut>()
    private val ioLock = Any()

    private val _presets = MutableStateFlow(loadAllPresetsSync())
    val presets: StateFlow<List<LutPreset>> = _presets.asStateFlow()

    fun findById(id: String): LutPreset? {
        if (id.isBlank()) return null
        return _presets.value.firstOrNull { it.id == id }
    }

    suspend fun loadCubeLut(id: String): CubeLut? {
        val preset = findById(id) ?: return null
        synchronized(cacheLock) {
            cache[id]?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            val loaded = runCatching {
                if (preset.isBuiltIn) {
                    appContext.assets.open(preset.assetPath).use {
                        CubeLut.readBinary(it, title = preset.name)
                    }
                } else {
                    File(customDir, preset.customFileName).inputStream().use {
                        CubeLut.readBinary(it, title = preset.name)
                    }
                }
            }.getOrNull()
            if (loaded != null) {
                synchronized(cacheLock) {
                    cache[id] = loaded
                }
            }
            loaded
        }
    }

    suspend fun importFromUri(uri: Uri): Result<LutPreset> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "custom.cube"
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                importCubeStream(displayName, stream).getOrThrow()
            } ?: throw IllegalStateException("无法读取所选 LUT 文件")
        }
    }

    suspend fun importCubeStream(displayName: String, input: InputStream): Result<LutPreset> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stem = displayName.substringAfterLast('/').substringBeforeLast('.').trim()
                    .ifEmpty { "Custom LUT" }
                val lut = CubeLut.parseCube(input, fallbackTitle = stem, targetSize = CubeLut.STANDARD_SIZE)
                val cleanName = lut.title.trim().ifEmpty { stem }
                val shortTag = deriveShortTag(cleanName)
                val id = "custom_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                val binName = "$id.nlut"

                synchronized(ioLock) {
                    customDir.mkdirs()
                    File(customDir, binName).outputStream().use { lut.writeBinary(it) }
                    val customList = loadCustomPresetsSync().toMutableList()
                    val preset = LutPreset(
                        id = id,
                        name = cleanName,
                        shortTag = shortTag,
                        subtitle = "自定义 · ${lut.size}×${lut.size}×${lut.size}",
                        isBuiltIn = false,
                        category = LutCategory.CUSTOM,
                        customFileName = binName,
                        gridSize = lut.size,
                    )
                    customList.add(preset)
                    saveCustomManifestSync(customList)
                    synchronized(cacheLock) {
                        cache[id] = lut
                    }
                    _presets.value = BUILTIN_PRESETS + customList
                    preset
                }
            }
        }

    suspend fun deleteCustomLut(id: String) = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val current = loadCustomPresetsSync()
            val target = current.firstOrNull { it.id == id } ?: return@synchronized
            File(customDir, target.customFileName).delete()
            val updated = current.filterNot { it.id == id }
            saveCustomManifestSync(updated)
            synchronized(cacheLock) {
                cache.remove(id)
            }
            _presets.value = BUILTIN_PRESETS + updated
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    }.getOrNull()

    private fun loadAllPresetsSync(): List<LutPreset> = BUILTIN_PRESETS + loadCustomPresetsSync()

    private fun loadCustomPresetsSync(): List<LutPreset> {
        if (!manifestFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(manifestFile.readText(Charsets.UTF_8))
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val fileName = o.optString("customFileName", "")
                    if (fileName.isNotEmpty() && File(customDir, fileName).exists()) {
                        add(
                            LutPreset(
                                id = o.getString("id"),
                                name = o.getString("name"),
                                shortTag = o.optString("shortTag", deriveShortTag(o.getString("name"))),
                                subtitle = o.optString("subtitle", "自定义 3D LUT"),
                                isBuiltIn = false,
                                category = LutCategory.CUSTOM,
                                customFileName = fileName,
                                gridSize = o.optInt("gridSize", CubeLut.STANDARD_SIZE),
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCustomManifestSync(customList: List<LutPreset>) {
        customDir.mkdirs()
        val arr = JSONArray()
        customList.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("shortTag", p.shortTag)
                    put("subtitle", p.subtitle)
                    put("customFileName", p.customFileName)
                    put("gridSize", p.gridSize)
                }
            )
        }
        val tmp = File(customDir, "manifest.json.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(manifestFile)) {
            manifestFile.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val BUILTIN_NIKON_NLOG = "builtin_nikon_nlog_709"

        val BUILTIN_PRESETS: List<LutPreset> = listOf(
            LutPreset(
                id = BUILTIN_NIKON_NLOG,
                name = "Nikon Rec.709",
                shortTag = "709",
                subtitle = "尼康官方 Rec.709 标准还原",
                isBuiltIn = true,
                category = LutCategory.OFFICIAL,
                assetPath = "luts/nikon_nlog_709.nlut",
            ),
            LutPreset(
                id = "builtin_red_filmbias",
                name = "RED FilmBias",
                shortTag = "FilmBias",
                subtitle = "RED 电影胶片还原",
                isBuiltIn = true,
                category = LutCategory.OFFICIAL,
                assetPath = "luts/red_filmbias.nlut",
            ),
            LutPreset(
                id = "builtin_red_filmbias_offset",
                name = "RED FilmBias Offset",
                shortTag = "Offset",
                subtitle = "RED 暖调胶片风格",
                isBuiltIn = true,
                category = LutCategory.OFFICIAL,
                assetPath = "luts/red_filmbias_offset.nlut",
            ),
            LutPreset(
                id = "builtin_red_bleachbypass",
                name = "RED BleachBypass",
                shortTag = "Bleach",
                subtitle = "RED 银留高反差风格",
                isBuiltIn = true,
                category = LutCategory.OFFICIAL,
                assetPath = "luts/red_bleachbypass.nlut",
            ),
            LutPreset(
                id = "builtin_red_achromic",
                name = "RED Achromic",
                shortTag = "Achromic",
                subtitle = "RED 高质感黑白电影",
                isBuiltIn = true,
                category = LutCategory.OFFICIAL,
                assetPath = "luts/red_achromic.nlut",
            ),
            LutPreset(
                id = "builtin_ns_neutral",
                name = "NikonSnap Neutral",
                shortTag = "Neutral",
                subtitle = "自研自然通透还原",
                isBuiltIn = true,
                category = LutCategory.ORIGINAL,
                assetPath = "luts/ns_neutral.nlut",
            ),
            LutPreset(
                id = "builtin_ns_admiralty",
                name = "NikonSnap Admiralty",
                shortTag = "Admiralty",
                subtitle = "自研港风胶片 · Admiralty",
                isBuiltIn = true,
                category = LutCategory.ORIGINAL,
                assetPath = "luts/ns_admiralty.nlut",
            ),
            LutPreset(
                id = "builtin_ns_causeway",
                name = "NikonSnap Causeway",
                shortTag = "Causeway",
                subtitle = "自研港风胶片 · Causeway",
                isBuiltIn = true,
                category = LutCategory.ORIGINAL,
                assetPath = "luts/ns_causeway.nlut",
            ),
            LutPreset(
                id = "builtin_ns_diamond",
                name = "NikonSnap Diamond",
                shortTag = "Diamond",
                subtitle = "自研港风胶片 · Diamond",
                isBuiltIn = true,
                category = LutCategory.ORIGINAL,
                assetPath = "luts/ns_diamond.nlut",
            ),
            LutPreset(
                id = "builtin_ns_monkok",
                name = "NikonSnap Monkok",
                shortTag = "Monkok",
                subtitle = "自研港风胶片 · Monkok",
                isBuiltIn = true,
                category = LutCategory.ORIGINAL,
                assetPath = "luts/ns_monkok.nlut",
            ),
        )

        internal fun deriveShortTag(name: String): String {
            val clean = name.trim().replace(Regex("\\s+"), " ")
            return if (clean.length <= 14) clean else clean.take(14).trim()
        }
    }
}
