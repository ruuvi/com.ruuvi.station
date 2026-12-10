package com.ruuvi.station.network.domain

import com.ruuvi.station.app.locale.LocaleInteractor
import com.ruuvi.station.app.locale.normalizeProfileLanguage
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.network.data.response.NetworkUserSettings
import com.ruuvi.station.units.domain.UnitsConverter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

class NetworkApplicationSettings (
    private val tokenRepository: NetworkTokenRepository,
    private val networkRepository: RuuviNetworkRepository,
    private val networkInteractor: RuuviNetworkInteractor,
    private val preferencesRepository: PreferencesRepository,
    private val unitsConverter: UnitsConverter,
    private val localeInteractor: LocaleInteractor
    ) {

    private val profileLanguageSync = Mutex()

    private fun getToken() = tokenRepository.getTokenInfo()


    suspend fun updateSettingsFromNetwork() {
        getToken()?.token?.let { token ->
            val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
            val profileLanguageAtStart = preferencesRepository.getNetworkSetting(name)
            val response = networkRepository.getUserSettings(token)
            if (response?.data != null && response.isSuccess() && getToken()?.token == token) {
                val cloudSettings = response.data.settings
                profileLanguageSync.withLock {
                    // A settings response can arrive after a language selection on this device.
                    if (networkInteractor.signedIn && getToken()?.token == token &&
                        preferencesRepository.getNetworkSetting(name) == profileLanguageAtStart
                    ) {
                        syncProfileLanguage(cloudSettings)
                    }
                }
                if (cloudSettings.isEmpty()) {
                    syncAllLocalSettingsToCloud()
                    return
                }
                syncLocalAndCloudSettings(cloudSettings)
            }
        }
    }

    private fun syncLocalAndCloudSettings(settings: NetworkUserSettings) {
        NetworkSettingNames.TRACKED_SETTINGS.forEach { settingName ->
            if (settingName == NetworkSettingNames.PROFILE_LANGUAGE_CODE) return@forEach
            val cloudValue = settings.valueFor(settingName)
            val cloudTimestamp = settings.timestampFor(settingName)
            val localTimestamp = preferencesRepository.getNetworkSettingLastUpdated(settingName)

            when {
                cloudValue == null -> {
                    if (localTimestamp > 0L) {
                        pushLocalSettingToCloud(settingName, localTimestamp)
                    }
                }
                cloudTimestamp > localTimestamp -> {
                    applyCloudSetting(settingName, settings, cloudTimestamp)
                }
                localTimestamp > cloudTimestamp -> {
                    pushLocalSettingToCloud(settingName, localTimestamp)
                }
                cloudTimestamp == 0L -> {
                    val currentTimestamp = System.currentTimeMillis() / 1000
                    applyCloudSetting(settingName, settings, currentTimestamp)
                }
            }
        }
    }

    private fun syncAllLocalSettingsToCloud() {
        NetworkSettingNames.TRACKED_SETTINGS.forEach { settingName ->
            if (settingName == NetworkSettingNames.PROFILE_LANGUAGE_CODE) return@forEach
            val localTimestamp = ensureLocalSettingTimestamp(settingName)
            pushLocalSettingToCloud(settingName, localTimestamp)
        }
    }

    private fun applyCloudSetting(settingName: String, settings: NetworkUserSettings, timestamp: Long) {
        preferencesRepository.setNetworkSetting(settingName, settings.valueFor(settingName), timestamp)
    }

    private fun pushLocalSettingToCloud(settingName: String, timestamp: Long) {
        if (!networkInteractor.signedIn) return
        val value = localSettingValue(settingName) ?: return
        networkInteractor.updateUserSetting(settingName, value, timestamp)
    }

    private fun localSettingValue(settingName: String): String? {
        return when (settingName) {
            NetworkSettingNames.PROFILE_LANGUAGE_CODE -> normalizeProfileLanguage(
                preferencesRepository.getNetworkSetting(settingName)
            ) ?: localeInteractor.getProfileLanguage()
            else -> preferencesRepository.getNetworkSetting(settingName)
        }
    }

    private fun ensureLocalSettingTimestamp(settingName: String): Long {
        val localTimestamp = preferencesRepository.getNetworkSettingLastUpdated(settingName)
        return if (localTimestamp > 0L) {
            localTimestamp
        } else {
            markLocalSettingUpdated(settingName)
        }
    }

    private fun markLocalSettingUpdated(settingName: String): Long {
        val timestamp = System.currentTimeMillis() / 1000
        val value = localSettingValue(settingName)
        preferencesRepository.setNetworkSetting(settingName, value, timestamp)
        return timestamp
    }


    fun updateNetworkSetting(settingName: String) {
        val timestamp = markLocalSettingUpdated(settingName)
        if (networkInteractor.signedIn) {
            val value = preferencesRepository.getNetworkSetting(settingName) ?: return
            Timber.d("NetworkApplicationSettings-updateNetworkSetting: $settingName = $value")
            networkInteractor.updateUserSetting(settingName, value, timestamp)
        }
    }

    suspend fun uploadChangedAppLanguage() {
        profileLanguageSync.withLock {
            if (!networkInteractor.signedIn) return@withLock
            val local = normalizeProfileLanguage(
                preferencesRepository.getNetworkSetting(NetworkSettingNames.PROFILE_LANGUAGE_CODE)
            )
            uploadAppLanguageIfChanged(local, localeInteractor.getProfileLanguage())
        }
    }

    private suspend fun syncProfileLanguage(settings: NetworkUserSettings) {
        val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
        val local = normalizeProfileLanguage(preferencesRepository.getNetworkSetting(name))
        val localTimestamp = preferencesRepository.getNetworkSettingLastUpdated(name)
        val cloud = settings.valueFor(name)?.let { normalizeProfileLanguage(it) ?: "en" }
        val cloudTimestamp = settings.timestampFor(name)
        val current = localeInteractor.getProfileLanguage()
        if (uploadAppLanguageIfChanged(local, current)) return
        when {
            cloud == null && localTimestamp == 0L -> saveAndUploadProfileLanguage(current)
            cloud == null || localTimestamp > cloudTimestamp -> pushLocalSettingToCloud(name, localTimestamp)
            cloud != local || cloudTimestamp != localTimestamp -> {
                preferencesRepository.setNetworkSetting(name, cloud, cloudTimestamp)
                localeInteractor.applyProfileLanguage(cloud)
            }
        }
    }

    private fun uploadAppLanguageIfChanged(previous: String?, current: String): Boolean {
        if (previous == null || previous == current) return false
        saveAndUploadProfileLanguage(current)
        return true
    }

    private fun saveAndUploadProfileLanguage(language: String) {
        val name = NetworkSettingNames.PROFILE_LANGUAGE_CODE
        val timestamp = System.currentTimeMillis() / 1000
        preferencesRepository.setNetworkSetting(name, language, timestamp)
        networkInteractor.updateUserSetting(name, language, timestamp)
    }

    fun updateSensorsOrder() {
        val timestamp = markLocalSettingUpdated(NetworkSettingNames.SENSOR_ORDER)
        if (networkInteractor.signedIn) {
            val value = preferencesRepository.getNetworkSetting(NetworkSettingNames.SENSOR_ORDER)
            if (value != null) {
                Timber.d("NetworkApplicationSettings-updateSensorsOrder: $value")
                networkInteractor.updateUserSetting(NetworkSettingNames.SENSOR_ORDER, value, timestamp)
            }
        }
    }
}
