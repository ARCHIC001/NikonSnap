package dev.nikonsnap.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class AppSettings(
    val lastCameraIp: String? = null,
    val lastCameraSsid: String? = null,
    val lastCameraName: String? = null,
    val autoReconnect: Boolean = true,
    val keepAliveMs: Long = DEFAULT_KEEPALIVE_MS,
    val subnetScanEnabled: Boolean = false,
    val organizeByModelAndDate: Boolean = false,
    val jpgHdrEnabled: Boolean = true,
    val jpgHdrEngine: Int = 2,
    val defaultHifExportMode: Int = 3,
    val defaultVideoLutId: String = LutRepository.BUILTIN_NIKON_NLOG,
) {
    companion object {
        const val DEFAULT_KEEPALIVE_MS = 20_000L
    }
}

class SettingsRepository(private val dataStore: DataStore<Preferences>) {

    val settings: Flow<AppSettings> = dataStore.data.map { p ->
        AppSettings(
            lastCameraIp = p[KEY_LAST_IP],
            lastCameraSsid = p[KEY_LAST_SSID],
            lastCameraName = p[KEY_LAST_NAME],
            autoReconnect = p[KEY_AUTO_RECONNECT] ?: true,
            keepAliveMs = p[KEY_KEEPALIVE] ?: AppSettings.DEFAULT_KEEPALIVE_MS,
            subnetScanEnabled = p[KEY_SUBNET_SCAN] ?: false,
            organizeByModelAndDate = p[KEY_ORGANIZE_BY_MODEL_DATE] ?: false,
            jpgHdrEnabled = p[KEY_JPG_HDR_ENABLED] ?: true,
            jpgHdrEngine = p[KEY_JPG_HDR_ENGINE] ?: 2,
            defaultHifExportMode = p[KEY_DEFAULT_HIF_EXPORT_MODE] ?: 3,
            defaultVideoLutId = p[KEY_DEFAULT_VIDEO_LUT_ID] ?: LutRepository.BUILTIN_NIKON_NLOG,
        )
    }

    suspend fun setLastCamera(ip: String?, ssid: String?, name: String?) {
        dataStore.edit { p ->
            if (ip != null) p[KEY_LAST_IP] = ip else p.remove(KEY_LAST_IP)
            if (ssid != null) p[KEY_LAST_SSID] = ssid else p.remove(KEY_LAST_SSID)
            if (name != null) p[KEY_LAST_NAME] = name else p.remove(KEY_LAST_NAME)
        }
    }

    suspend fun clearLastCamera() = setLastCamera(null, null, null)

    suspend fun setAutoReconnect(value: Boolean) {
        dataStore.edit { it[KEY_AUTO_RECONNECT] = value }
    }

    suspend fun setKeepAliveMs(value: Long) {
        dataStore.edit { it[KEY_KEEPALIVE] = value }
    }

    suspend fun setSubnetScanEnabled(value: Boolean) {
        dataStore.edit { it[KEY_SUBNET_SCAN] = value }
    }

    suspend fun setOrganizeByModelAndDate(value: Boolean) {
        dataStore.edit { it[KEY_ORGANIZE_BY_MODEL_DATE] = value }
    }

    suspend fun setJpgHdrEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_JPG_HDR_ENABLED] = enabled }
    }

    suspend fun setJpgHdrEngine(code: Int) {
        dataStore.edit { it[KEY_JPG_HDR_ENGINE] = code }
    }

    suspend fun setDefaultHifExportMode(code: Int) {
        dataStore.edit { it[KEY_DEFAULT_HIF_EXPORT_MODE] = code }
    }

    suspend fun setDefaultVideoLutId(lutId: String) {
        dataStore.edit { it[KEY_DEFAULT_VIDEO_LUT_ID] = lutId }
    }

    private companion object {
        val KEY_LAST_IP = stringPreferencesKey("last_camera_ip")
        val KEY_LAST_SSID = stringPreferencesKey("last_camera_ssid")
        val KEY_LAST_NAME = stringPreferencesKey("last_camera_name")
        val KEY_AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val KEY_KEEPALIVE = longPreferencesKey("keep_alive_ms")
        val KEY_SUBNET_SCAN = booleanPreferencesKey("subnet_scan")
        val KEY_ORGANIZE_BY_MODEL_DATE = booleanPreferencesKey("organize_by_model_date")
        val KEY_JPG_HDR_ENABLED = booleanPreferencesKey("jpg_hdr_enabled")
        val KEY_JPG_HDR_ENGINE = intPreferencesKey("jpg_hdr_engine")
        val KEY_DEFAULT_HIF_EXPORT_MODE = intPreferencesKey("default_hif_export_mode")
        val KEY_DEFAULT_VIDEO_LUT_ID = stringPreferencesKey("default_video_lut_id")
    }
}
