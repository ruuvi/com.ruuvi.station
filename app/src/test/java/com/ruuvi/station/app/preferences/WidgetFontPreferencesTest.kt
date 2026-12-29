package com.ruuvi.station.app.preferences

import android.app.Application
import com.ruuvi.station.widgets.data.WidgetFontOffsets
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetFontPreferencesTest {
    private fun repository() = PreferencesRepository(Preferences(RuntimeEnvironment.getApplication()))

    @Test
    fun `defaults are used until the user makes a choice`() {
        assertEquals(WidgetFontOffsets.DEFAULT, repository().getSimpleWidgetFontOffsets())
        assertEquals(WidgetFontOffsets.DEFAULT, repository().getComplexWidgetFontOffsets())
    }

    @Test
    fun `every font of both widgets persists separately`() {
        val simple = WidgetFontOffsets(1, 2, 3, -4, 5)
        val complex = WidgetFontOffsets(-1, 0, 12, -6, 4)
        repository().setSimpleWidgetFontOffsets(simple)
        repository().setComplexWidgetFontOffsets(complex)

        assertEquals(simple, repository().getSimpleWidgetFontOffsets())
        assertEquals(complex, repository().getComplexWidgetFontOffsets())
    }

    @Test
    fun `invalid stored values fall back to defaults and stay in range`() {
        assertEquals(
            WidgetFontOffsets(value = WidgetFontOffsets.MAX_OFFSET),
            WidgetFontOffsets.decode("VALUE=99,UNIT=abc,OTHER=3"),
        )
    }
}
