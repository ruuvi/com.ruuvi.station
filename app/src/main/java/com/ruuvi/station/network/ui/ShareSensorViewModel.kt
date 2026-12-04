package com.ruuvi.station.network.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.ruuvi.station.R
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.UiEvent
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.util.ui.ToastDuration
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.SensorShareListRepository
import com.ruuvi.station.network.data.request.SensorDenseRequest
import com.ruuvi.station.network.data.response.UserVerifyResponseBody
import com.ruuvi.station.network.domain.NetworkShareListInteractor
import com.ruuvi.station.network.domain.NetworkTokenRepository
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import timber.log.Timber

class ShareSensorViewModel (
    val sensorId: String,
    val ruuviNetworkInteractor: RuuviNetworkInteractor,
    val networkShareListInteractor: NetworkShareListInteractor,
    val sensorShareListRepository: SensorShareListRepository,
    val sensorSettingsRepository: SensorSettingsRepository,
    val preferencesRepository: PreferencesRepository,
    val networkTokenRepository: NetworkTokenRepository
) : ViewModel() {

    private val emails = MutableLiveData<List<String>>()
    val emailsObserve: LiveData<List<String>> = emails

    private val pendingEmails = MutableLiveData<List<String>>()
    val pendingEmailsObserve: LiveData<List<String>> = pendingEmails

    private val canShare = MutableLiveData<Boolean> (false)
    val canShareObserve: LiveData<Boolean> = canShare

    private val _uiEvent = MutableSharedFlow<UiEvent> ()
    val uiEvent: SharedFlow<UiEvent> = _uiEvent

    val maxSharesPerSensor: MutableLiveData<Int> = MutableLiveData(preferencesRepository.getSubscriptionMaxSharesPerSensor())
    val maxSharesTotal: MutableLiveData<Int> = MutableLiveData(preferencesRepository.getSubscriptionMaxSharesTotal())
    val usedSharesTotal: MutableLiveData<Int> = MutableLiveData(preferencesRepository.getSubscriptionUsedSharesTotal())

    val useWebShare: LiveData<Boolean> = MutableLiveData<Boolean> (preferencesRepository.getUseWebShare())

    private val handler = CoroutineExceptionHandler { _, exception ->
        CoroutineScope(Dispatchers.Main).launch {
            _uiEvent.emit(shareResultToast(UiText.DynamicString(exception.message ?: ""), ToastDuration.Long))
        }
    }

    init {
        observeShareListUpdates()
        val sensorSettings = sensorSettingsRepository.getSensorSettings(sensorId)
        if (sensorSettings?.canShare == null) {
            val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
                Timber.e(throwable, "Failed to check sensor status")
            }
            (viewModelScope + coroutineExceptionHandler).launch {
                val denseData = ruuviNetworkInteractor.getSensorDenseLastData(
                    SensorDenseRequest(
                        sensor = sensorId,
                        sharedToOthers = true,
                        sharedToMe = true,
                        measurements = false,
                        alerts = false
                    )
                )
                if (denseData != null && denseData.isSuccess()) {
                    networkShareListInteractor.updateSharingInfo(denseData)
                    val sensorResponse = denseData.data?.sensors?.firstOrNull{it.sensor == sensorId}
                    canShare.value = sensorResponse?.canShare ?: false
                    setEmailsFromRepository()
                }
            }

        } else {
            canShare.value = sensorSettings.canShare ?: false
            setEmailsFromRepository()
        }
    }

    private fun observeShareListUpdates() {
        viewModelScope.launch {
            sensorShareListRepository.shareListUpdates
                .collect { updatedSensorId ->
                    if (updatedSensorId == sensorId) {
                        setEmailsFromRepository()
                    } else {
                        updateSubscriptionShareLimits()
                    }
                }
        }
    }

    fun getWebViewToken(): String? {
        val tokenInfo = networkTokenRepository.getTokenInfo()
        if (tokenInfo != null) {
            val userRegisterResponse = UserVerifyResponseBody(tokenInfo.email, tokenInfo.token, false)
            return Gson().toJson(userRegisterResponse)
        } else {
            return null
        }

    }

    fun getUrl(): String {
        return "https://station.ruuvi.com/shares?sensor=$sensorId&minimalMode=true"
    }
    private fun setEmailsFromRepository() {
        val shareList = sensorShareListRepository.getShareListForSensor(sensorId)
        emails.value = shareList.filter { !it.pending }.map { it.userEmail }
        pendingEmails.value = shareList.filter { it.pending }.map { it.userEmail }
        updateSubscriptionShareLimits()
    }

    private fun updateSubscriptionShareLimits() {
        maxSharesPerSensor.value = preferencesRepository.getSubscriptionMaxSharesPerSensor()
        maxSharesTotal.value = preferencesRepository.getSubscriptionMaxSharesTotal()
        usedSharesTotal.value = preferencesRepository.getSubscriptionUsedSharesTotal()
    }

    fun shareTag(email: String) {
        ruuviNetworkInteractor.shareSensor(email, sensorId, handler) { response ->
            if (response?.isSuccess() == true) {
                if (response.data?.invited == true) {
                    // A short confirmation only: the pending-invitations section that now lists
                    // this email explains the account requirement and stays on screen.
                    CoroutineScope(Dispatchers.Main).launch{
                        _uiEvent.emit(shareResultToast(UiText.StringResource(R.string.successfully_shared)))
                    }
                    sensorShareListRepository.insertToShareList(sensorId, email, true)
                    setEmailsFromRepository()
                } else {
                    CoroutineScope(Dispatchers.Main).launch{
                        _uiEvent.emit(shareResultToast(UiText.StringResource(R.string.successfully_shared)))
                    }
                    sensorShareListRepository.insertToShareList(sensorId, email, false)
                    setEmailsFromRepository()
                }
            } else {
                val error = response?.error ?: "Unknown error"
                CoroutineScope(Dispatchers.Main).launch{
                    _uiEvent.emit(shareResultToast(UiText.DynamicString(error), ToastDuration.Long))
                }
            }
        }
    }

    fun unshareTag(email: String) {
        ruuviNetworkInteractor.unshareSensor(email, sensorId, handler) { response ->
            if (response?.isSuccess() == true) {
                sensorShareListRepository.deleteFromShareList(sensorId, email)
                setEmailsFromRepository()
            } else {
                val error = response?.error ?: "Unknown error"
                CoroutineScope(Dispatchers.Main).launch{
                    _uiEvent.emit(shareResultToast(UiText.DynamicString(error), ToastDuration.Long))
                }
            }
        }
    }

    // A share or unshare result supersedes the previous one, so it replaces it instead of waiting.
    private fun shareResultToast(message: UiText, duration: ToastDuration = ToastDuration.Short) =
        UiEvent.ShowToast(message, duration, replaceCurrent = true)
}
