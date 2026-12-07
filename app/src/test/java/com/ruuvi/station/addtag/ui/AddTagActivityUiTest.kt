package com.ruuvi.station.addtag.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import com.ruuvi.station.R
import com.ruuvi.station.app.permissions.PermissionsInteractor
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.tagdetails.ui.SensorCardActivity
import com.ruuvi.station.util.BackgroundScanModes
import com.ruuvi.station.util.ui.BottomFadingEdgeListView
import com.ruuvi.station.util.ui.RuuviToast
import com.ruuvi.station.util.ui.UiTestApplication
import com.ruuvi.station.util.ui.latestToastText
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.mockConstruction
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = UiTestApplication::class, sdk = [24, 25, 35], qualifiers = "en-rUS-notnight-mdpi")
class AddTagActivityUiTest {
    private val viewModel = mock<AddTagActivityViewModel>()
    private val preferences = mock<PreferencesRepository>()
    private val tags = MutableStateFlow<List<RuuviTagEntity>>(emptyList())
    private var oldMode = AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
    // Every PermissionsInteractor the activity creates is a mock, so no permission dialog opens.
    private lateinit var permissionsInteractors: MockedConstruction<PermissionsInteractor>

    @Before fun setUp() {
        // A toast left on screen by an earlier test would make this test's toasts wait.
        RuuviToast.cancel()
        oldMode = AppCompatDelegate.getDefaultNightMode()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        permissionsInteractors = mockConstruction()
        whenever(viewModel.sensorFlow).thenReturn(tags)
        whenever(viewModel.nfcSupported).thenReturn(false)
        whenever(preferences.getBackgroundScanMode()).thenReturn(BackgroundScanModes.DISABLED)
        (RuntimeEnvironment.getApplication() as UiTestApplication).apply {
            addTagViewModel = viewModel
            this.preferences = this@AddTagActivityUiTest.preferences
        }
    }

    @After fun tearDown() {
        RuuviToast.cancel()
        permissionsInteractors.close()
        AppCompatDelegate.setDefaultNightMode(oldMode)
    }

    @Test
    fun `light header and navigation fallback remain legible`() {
        withActivity { activity ->
            assertEquals(Color.WHITE, (activity.binding.root.background as ColorDrawable).color)
            assertEquals(activity.getColor(R.color.titan), activity.binding.toolbar.children.filterIsInstance<android.widget.TextView>().first().currentTextColor)
            assertTrue(WindowCompat.getInsetsController(activity.window, activity.binding.root).isAppearanceLightStatusBars)
            assertEquals(
                if (Build.VERSION.SDK_INT < 26) activity.getColor(R.color.titan) else Color.TRANSPARENT,
                activity.window.navigationBarColor,
            )
            assertEquals(View.GONE, activity.binding.content.nfcHintTextView.visibility)
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-night-mdpi")
    fun `dark header and icons remain unchanged`() {
        whenever(viewModel.nfcSupported).thenReturn(true)
        withActivity { activity ->
            assertEquals(activity.getColor(R.color.titan), (activity.binding.root.background as ColorDrawable).color)
            assertFalse(WindowCompat.getInsetsController(activity.window, activity.binding.root).isAppearanceLightStatusBars)
            assertEquals(View.VISIBLE, activity.binding.content.nfcHintTextView.visibility)
        }
    }

    @Test
    @Config(sdk = [35])
    fun `sensor updates replace empty state and apply padding inside fading list`() {
        withActivity { activity ->
            assertEquals(View.VISIBLE, activity.binding.content.noSensorsLayout.visibility)
            tags.value = List(12) { sensor(it + 1) }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.GONE, activity.binding.content.noSensorsLayout.visibility)
            assertEquals(12, activity.binding.content.tagListView.adapter.count)
            assertTrue(activity.binding.content.tagListView is BottomFadingEdgeListView)
            ViewCompat.dispatchApplyWindowInsets(
                activity.binding.root,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 24, 0, 48)).build(),
            )
            assertEquals(24, activity.binding.root.paddingTop)
            assertEquals(0, activity.binding.root.paddingBottom)
            assertEquals(48, activity.binding.content.tagListView.paddingBottom)
            assertFalse(activity.binding.content.tagListView.clipToPadding)
        }
    }

    @Test
    fun `real sensor can be added but existing favourite is rejected`() {
        val sensor = sensor(1)
        tags.value = listOf(sensor)
        whenever(viewModel.getTagById(sensor.id!!)).thenReturn(sensor.copy(favorite = true))
        withActivity { activity ->
            activity.binding.content.tagListView.performItemClick(View(activity), 0, 0)
            assertEquals(activity.getString(R.string.sensor_already_added), latestToastText())
            verify(viewModel, never()).makeSensorFavorite(anyOrNull())
            whenever(viewModel.getTagById(sensor.id!!)).thenReturn(sensor)
            activity.binding.content.tagListView.performItemClick(View(activity), 0, 0)
            verify(viewModel).makeSensorFavorite(sensor)
            assertEquals(
                SensorCardActivity::class.java.name,
                shadowOf(activity).nextStartedActivity.component?.className,
            )
        }
    }

    @Test
    @Config(sdk = [35])
    fun `denied add-sensor permission offers the settings dialog`() {
        withActivity { activity ->
            activity.onRequestPermissionsResult(
                PermissionsInteractor.REQUEST_CODE_PERMISSIONS,
                arrayOf(Manifest.permission.BLUETOOTH_SCAN),
                intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            verify(permissionsInteractors.constructed().single(), times(1)).showPermissionSettingsDialog()
        }
    }

    private fun sensor(index: Int) = RuuviTagEntity(
        id = "AA:BB:CC:DD:EE:%02X".format(index),
        rssi = -40 - index,
        dataFormat = 5,
    )

    private fun withActivity(assertions: (AddTagActivity) -> Unit) {
        val controller = Robolectric.buildActivity(AddTagActivity::class.java).setup().visible()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertions(controller.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
