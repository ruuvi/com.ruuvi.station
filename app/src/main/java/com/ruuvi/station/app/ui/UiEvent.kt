package com.ruuvi.station.app.ui

import com.ruuvi.station.util.ui.ToastDuration

sealed class UiEvent {
    data class Navigate(val route: String, val popBackStack: Boolean = false): UiEvent()
    data class NavigateNew(val route: Any, val popBackStack: Boolean = false): UiEvent()
    object NavigateUp: UiEvent()
    object Finish: UiEvent()
    /**
     * Shows [message] as a toast. It waits for a different visible toast unless [replaceCurrent]
     * is true, for a step that supersedes the previous one (e.g. a save result).
     */
    data class ShowToast(
        val message: UiText,
        val duration: ToastDuration = ToastDuration.Short,
        val replaceCurrent: Boolean = false,
    ): UiEvent()
    data class ShowPopup(val message: UiText): UiEvent()
    data class Progress(val inProgress: Boolean, val message: UiText?): UiEvent()
}
