package com.ruuvi.station.tagdetails.di

import com.ruuvi.station.export.CsvExporter
import com.ruuvi.station.export.ExportDataPreparator
import com.ruuvi.station.export.XlsxExporter
import com.ruuvi.station.tagdetails.domain.TagDetailsInteractor
import com.ruuvi.station.tagdetails.domain.TagViewModelArgs
import com.ruuvi.station.tagdetails.ui.SensorCardViewModel
import com.ruuvi.station.tagdetails.ui.SensorCardViewModelArguments
import com.ruuvi.station.tagdetails.ui.TagViewModel
import org.kodein.di.DI
import org.kodein.di.bind
import org.kodein.di.factory
import org.kodein.di.instance
import org.kodein.di.singleton

object TagDetailsInjectionModule {
    val module = DI.Module(TagDetailsInjectionModule.javaClass.name) {

        bind<TagDetailsInteractor>() with singleton {
            TagDetailsInteractor(instance(), instance(), instance(), instance(), instance())
        }

        bind<TagViewModel>() with factory { args: TagViewModelArgs ->
            TagViewModel(instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), sensorId = args.tagId)
        }

        bind<SensorCardViewModel>() with factory { arguments: SensorCardViewModelArguments ->
            SensorCardViewModel(arguments, instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance(), instance())
        }

        bind<com.ruuvi.station.history.ProgressiveHistoryRepository>() with singleton {
            com.ruuvi.station.history.ProgressiveHistoryRepository(instance(), instance(), instance(), instance(), instance(), instance(),
                com.ruuvi.station.history.HistoryTransport(clock = instance()))
        }
        // One server clock for history requests and the app's ordinary API traffic.
        bind<com.ruuvi.station.history.HistoryClock>() with singleton { com.ruuvi.station.history.HistoryClock() }
        bind<com.ruuvi.station.export.HistoryRecordExporter>() with singleton {
            com.ruuvi.station.export.HistoryRecordExporter(instance(), instance(), instance())
        }

        bind<ExportDataPreparator>() with singleton { ExportDataPreparator(instance(), instance(), instance(), instance(), instance()) }

        bind<CsvExporter>() with singleton { CsvExporter(instance(), instance()) }

        bind<XlsxExporter>() with singleton { XlsxExporter(instance(), instance()) }
    }
}