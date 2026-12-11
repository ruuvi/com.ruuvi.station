package com.ruuvi.station.tagsettings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.network.domain.RuuviNetworkInteractor
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tagsettings.domain.TagSettingsInteractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import timber.log.Timber

class RemoveSensorViewModel(
    val sensorId: String,
    private val interactor: TagSettingsInteractor,
    private val networkInteractor: RuuviNetworkInteractor,
    private val networkDataSyncInteractor: NetworkDataSyncInteractor,
    // The removal runs outside viewModelScope: leaving the screen while it waits for the history
    // download to stop must not skip the delete.
    private val removalScope: CoroutineScope = CoroutineScope(Dispatchers.IO),
    ): ViewModel() {

    private val _sensorState = MutableStateFlow<RuuviTag>(requireNotNull(interactor.getFavouriteSensorById(sensorId)))
    val sensorState: StateFlow<RuuviTag> = _sensorState

    val sensorOwnedByUser: Flow<Boolean> = sensorState.mapNotNull {
        it.owner?.isNotEmpty() == true && it.owner.equals(networkInteractor.getEmail(), true)
    }

    private var _removeWithCloudData = MutableStateFlow(false)
    val removeWithCloudData: StateFlow<Boolean> = _removeWithCloudData

    private var removal: Job? = null

    fun setRemoveWithCloudData(value: Boolean) {
        _removeWithCloudData.value = value
    }

    /**
     * Removes the sensor, then calls [onRemoved] if the screen is still there. A history download
     * the graph started is stopped, and waited for, before the delete, so its later pages cannot
     * insert readings for the removed sensor.
     */
    fun removeSensor(onRemoved: () -> Unit) {
        Timber.d("removeSensor")
        if (removal != null) return
        val deleteData = _removeWithCloudData.value
        val job = removalScope.launch {
            networkDataSyncInteractor.stopHistorySync(sensorId)
            interactor.deleteTagsAndRelatives(sensorId, deleteData)
        }
        removal = job
        viewModelScope.launch {
            job.join()
            onRemoved()
        }
    }
}
