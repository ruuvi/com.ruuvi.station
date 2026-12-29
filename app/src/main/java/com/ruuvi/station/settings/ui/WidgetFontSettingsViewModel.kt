package com.ruuvi.station.settings.ui

import androidx.lifecycle.ViewModel
import com.ruuvi.station.widgets.data.WidgetFontElement
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import com.ruuvi.station.widgets.domain.WidgetFontSettingsInteractor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class WidgetFontSettingsViewModel(
    private val interactor: WidgetFontSettingsInteractor,
) : ViewModel() {

    private val _simpleOffsets = MutableStateFlow(interactor.getSimpleWidgetFontOffsets())
    val simpleOffsets: StateFlow<WidgetFontOffsets> = _simpleOffsets.asStateFlow()

    private val _complexOffsets = MutableStateFlow(interactor.getComplexWidgetFontOffsets())
    val complexOffsets: StateFlow<WidgetFontOffsets> = _complexOffsets.asStateFlow()

    fun changeSimpleFont(element: WidgetFontElement, delta: Int) =
        updateSimple(_simpleOffsets.value.let { it.with(element, it[element] + delta) })

    fun changeComplexFont(element: WidgetFontElement, delta: Int) =
        updateComplex(_complexOffsets.value.let { it.with(element, it[element] + delta) })

    fun resetToDefault() {
        updateSimple(WidgetFontOffsets.DEFAULT)
        updateComplex(WidgetFontOffsets.DEFAULT)
    }

    private fun updateSimple(offsets: WidgetFontOffsets) {
        if (offsets == _simpleOffsets.value) return
        interactor.setSimpleWidgetFontOffsets(offsets)
        _simpleOffsets.value = offsets
    }

    private fun updateComplex(offsets: WidgetFontOffsets) {
        if (offsets == _complexOffsets.value) return
        interactor.setComplexWidgetFontOffsets(offsets)
        _complexOffsets.value = offsets
    }
}
