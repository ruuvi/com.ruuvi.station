package com.ruuvi.station.settings.ui

import android.app.Activity
import android.app.LocaleConfig
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Build.VERSION_CODES.O
import android.os.Build.VERSION_CODES.TIRAMISU
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.ScaffoldState
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.constraintlayout.compose.Dimension
import com.ruuvi.station.R
import com.ruuvi.station.app.ui.UiEvent
import com.ruuvi.station.app.ui.components.DividerRuuvi
import com.ruuvi.station.app.ui.theme.RuuviStationTheme
import com.ruuvi.station.app.ui.theme.ruuviStationFonts
import com.ruuvi.station.util.BackgroundScanModes
import com.ruuvi.station.util.XIAOMI_MANUFACTURER
import java.util.*

fun shouldShowLanguageSelection(): Boolean {
    return Build.VERSION.SDK_INT >= TIRAMISU &&
            Build.MANUFACTURER.uppercase(Locale.getDefault()) != XIAOMI_MANUFACTURER
}

@Composable
fun SettingsList(
    scaffoldState: ScaffoldState,
    onNavigate: (String) -> Unit,
    viewModel: AppSettingsListViewModel
) {
    val context = LocalContext.current
    BackHandler() {
        (context as Activity).finish()
    }

    var intervalText = ""
    if (viewModel.getBackgroundScanMode() != BackgroundScanModes.DISABLED) {
        val bgScanInterval = viewModel.getBackgroundScanInterval()
        val min = bgScanInterval / 60
        val sec = bgScanInterval - min * 60
        if (min > 0) intervalText += min.toString() + " " + stringResource(R.string.min) + " "
        if (sec > 0) intervalText += sec.toString() + " " + stringResource(R.string.sec)
    } else {
        intervalText = stringResource(id = R.string.alert_subtitle_off)
    }

    val developerSettings = viewModel.developerFeatures.observeAsState()
    val temperatureUnit = viewModel.temperatureUnit.observeAsState(viewModel.getTemperatureUnit())
    val humidityUnit = viewModel.humidityUnit.observeAsState(viewModel.getHumidityUnit())
    val pressureUnit = viewModel.pressureUnit.observeAsState(viewModel.getPressureUnit())
    val globalUnitsSettingsEnabled = viewModel.shouldShowGlobalUnitsSettings()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues()
    ) {
        if (shouldShowLanguageSelection()) {
            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_language),
                    value = getDisplayedAppLanguage(context).displayLanguage,
                    onClick = {
                        val intent = Intent(android.provider.Settings.ACTION_APP_LOCALE_SETTINGS)
                        intent.data = Uri.parse("package:${context.packageName}")
                        context.startActivity(intent)
                    }
                )
            }
        }

        if (Build.VERSION.SDK_INT >= O) {
            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_alert_notifications),
                    value = null,
                    onClick = {
                        onNavigate.invoke(SettingsRoutes.ALERT_NOTIFICATIONS)
                    }
                )
            }
        }

        item {
            SettingsElement(
                name = stringResource(id = R.string.settings_appearance),
                value = null,
                onClick = { onNavigate.invoke(SettingsRoutes.APPEARANCE) }
            )
        }

        item {
            SettingsElement(
                name = WidgetFontStrings.TITLE,
                value = null,
                onClick = { onNavigate.invoke(SettingsRoutes.WIDGET_FONTS) }
            )
        }

        item {
            SettingsElement(
                name = stringResource(id = R.string.settings_background_scan),
                value = intervalText,
                onClick = { onNavigate.invoke(SettingsRoutes.BACKGROUNDSCAN) }
            )
        }

        if (globalUnitsSettingsEnabled) {
            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_global_units),
                    value = null,
                    onClick = { onNavigate.invoke(SettingsRoutes.GLOBAL_UNITS) }
                )
            }

            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_resolution),
                    value = null,
                    onClick = { onNavigate.invoke(SettingsRoutes.RESOLUTION) }
                )
            }
        } else {
            // TODO: Remove these when global resolution and unit setting is in production.
            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_temperature_unit),
                    value = stringResource(id = temperatureUnit.value.unit),
                    onClick = { onNavigate.invoke(SettingsRoutes.TEMPERATURE) }
                )
            }

            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_humidity_unit),
                    value = stringResource(id = humidityUnit.value.unit),
                    onClick = { onNavigate.invoke(SettingsRoutes.HUMIDITY) }
                )
            }

            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_pressure_unit ),
                    value = stringResource(id = pressureUnit.value.unit),
                    onClick = { onNavigate.invoke(SettingsRoutes.PRESSURE) }
                )
            }
        }

        if (viewModel.shouldShowCloudMode()) {
            item {
                SettingsElement(
                    name = stringResource(id = R.string.ruuvi_cloud),
                    value = null,
                    onClick = { onNavigate.invoke(SettingsRoutes.CLOUD) }
                )
            }
        }

        item {
            SettingsElement(
                name = stringResource(id = R.string.settings_chart),
                value = null,
                onClick = { onNavigate.invoke(SettingsRoutes.CHARTS) }
            )
        }

        item {
            SettingsElement(
                name = stringResource(id = R.string.settings_data_forwarding),
                value = null,
                onClick = { onNavigate.invoke(SettingsRoutes.DATAFORWARDING) }
            )
        }

        if (developerSettings.value == true) {
            item {
                SettingsElement(
                    name = stringResource(id = R.string.settings_developer),
                    value = null,
                    onClick = { onNavigate.invoke(SettingsRoutes.DEVELOPER) }
                )
            }
        }
    }
}

private fun getDisplayedAppLanguage(context: android.content.Context): Locale {
    if (Build.VERSION.SDK_INT < TIRAMISU) {
        return Locale.ENGLISH
    }

    val supportedLocales = LocaleConfig(context).supportedLocales
        ?.let { locales -> List(locales.size()) { locales[it] } }
        .orEmpty()
    val configuredLocales = context.resources.configuration.locales
        .let { locales -> List(locales.size()) { locales[it] } }

    return resolveAppLanguageLocale(configuredLocales, supportedLocales)
}

internal fun resolveAppLanguageLocale(
    configuredLocales: List<Locale>,
    supportedLocales: List<Locale>
): Locale {
    return configuredLocales.firstNotNullOfOrNull { configuredLocale ->
        supportedLocales.firstOrNull { supportedLocale ->
            configuredLocale.language.equals(supportedLocale.language, ignoreCase = true)
        }
    } ?: supportedLocales.firstOrNull() ?: Locale.ENGLISH
}

@Composable
fun SettingsElement(
    name: String,
    fixedHeight: Boolean = true,
    value: String? = null,
    description: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
    ) {
        val modifier = if (fixedHeight) {
            Modifier.defaultMinSize(minHeight = RuuviStationTheme.dimensions.settingsListHeight)
        } else {
            Modifier
        }

        ConstraintLayout(modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.4f)
            .padding(
                vertical = RuuviStationTheme.dimensions.screenPadding,
                horizontal = RuuviStationTheme.dimensions.screenPadding
            )
            .clickable(enabled = enabled, role = Role.Button) { onClick.invoke() }
        ) {
            val (caption, descElement, arrow) = createRefs()

            Column(modifier = Modifier
                .constrainAs(caption) {
                    top.linkTo(parent.top)
                    bottom.linkTo(parent.bottom)
                    start.linkTo(parent.absoluteLeft)
                    end.linkTo(descElement.start)
                    width = Dimension.fillToConstraints
                    height = Dimension.wrapContent
                },
            ) {

                Text(
                    style = RuuviStationTheme.typography.subtitle,
                    text = name,
                    textAlign = TextAlign.Left,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (!description.isNullOrEmpty()) {
                    Text(
                        style = RuuviStationTheme.typography.paragraph,
                        text = description,
                        textAlign = TextAlign.Left
                    )
                }
            }

            Column(modifier = Modifier
                .constrainAs(descElement) {
                    top.linkTo(parent.top)
                    bottom.linkTo(parent.bottom)
                    end.linkTo(arrow.start)
                },
            ) {
                if (!value.isNullOrEmpty()) {
                    Text(
                        style = RuuviStationTheme.typography.paragraph,
                        textAlign = TextAlign.End,
                        text = value,
                        maxLines = 1,
                        overflow = TextOverflow.Visible
                    )
                }
            }

            Image(
                painter = painterResource(id = R.drawable.arrow_forward_16),
                contentDescription = "",
                modifier = Modifier
                    .padding(start = RuuviStationTheme.dimensions.mediumPlus)
                    .constrainAs(arrow) {
                        top.linkTo(parent.top)
                        bottom.linkTo(parent.bottom)
                        end.linkTo(parent.end)
                    }
            )
        }
        DividerRuuvi()
    }
}
