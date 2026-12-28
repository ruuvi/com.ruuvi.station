package com.ruuvi.station.widgets.domain

import android.content.Context
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import com.ruuvi.station.widgets.update.WidgetRefreshScheduler
import com.ruuvi.station.widgets.update.WidgetRefreshTrigger

class WidgetFontSettingsInteractor(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository,
) {
    fun getSimpleWidgetFontOffsets(): WidgetFontOffsets =
        preferencesRepository.getSimpleWidgetFontOffsets()

    fun setSimpleWidgetFontOffsets(offsets: WidgetFontOffsets) {
        preferencesRepository.setSimpleWidgetFontOffsets(offsets)
        WidgetRefreshScheduler.enqueueSimpleRefreshAll(context, WidgetRefreshTrigger.SETTINGS)
    }

    fun getComplexWidgetFontOffsets(): WidgetFontOffsets =
        preferencesRepository.getComplexWidgetFontOffsets()

    fun setComplexWidgetFontOffsets(offsets: WidgetFontOffsets) {
        preferencesRepository.setComplexWidgetFontOffsets(offsets)
        WidgetRefreshScheduler.enqueueComplexRefreshAll(context, WidgetRefreshTrigger.SETTINGS)
    }
}
