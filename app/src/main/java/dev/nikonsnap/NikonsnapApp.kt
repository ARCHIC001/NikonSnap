package dev.nikonsnap

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import dev.nikonsnap.data.LutRepository
import dev.nikonsnap.data.SettingsRepository
import dev.nikonsnap.data.TransferDatabase

private val Context.dataStore by preferencesDataStore(name = "nikonsnap_settings")

class NikonsnapApp : Application() {

    lateinit var settings: SettingsRepository
        private set

    lateinit var database: TransferDatabase
        private set

    lateinit var lutRepository: LutRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(dataStore)
        database = TransferDatabase.build(this)
        lutRepository = LutRepository(this)
    }
}

val Context.nikonsnapApp: NikonsnapApp
    get() = applicationContext as NikonsnapApp
