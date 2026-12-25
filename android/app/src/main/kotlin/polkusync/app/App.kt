package polkusync.app

import android.app.Application
import android.content.res.Configuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import polkusync.core.Texts

@OptIn(kotlinx.coroutines.FlowPreview::class) // debounce
/** Die wenigen Objekte, die es je App-Prozess genau einmal gibt. */
class App : Application() {
    lateinit var settings: Settings
        private set
    lateinit var library: Library
        private set
    lateinit var tiles: TileStore
        private set
    lateinit var importer: Importer
        private set
    lateinit var names: NameStore
        private set
    lateinit var health: HealthStore
        private set

    lateinit var photos: PhotoStore
        private set

    /** Die beiden Backup-Ziele: eigener Server und Ordner auf dem Gerät. */
    lateinit var backups: List<BackupStore>
        private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Vor allem anderen: Sprache und Schreibweise für jeden Text, auch für die aus dem Kern.
        Texts.use(resources.configuration.locales[0])
        settings = Settings(this)
        library = Library(this)
        tiles = TileStore(this)
        health = HealthStore(this)
        photos = PhotoStore(this)
        importer = Importer(this, library, health, photos)
        names = NameStore(this, settings, library)
        backups = BackupKind.entries.map { BackupStore(this, it) }
        scope.launch { library.refresh() }
        scope.launch { health.current() }
        // Neue Aufzeichnungen oder ein umgelegter Schalter: fehlende Ortsnamen nachschlagen.
        scope.launch { library.summaries.collect { names.wake() } }
        scope.launch { settings.placeLookup.collect { names.wake() } }
        // Fotos, Namen und Workouts ändern sich auch ohne Abruf; gesammelt nach einer Minute Ruhe sichern.
        scope.launch {
            merge(photos.photos.drop(1), names.names.drop(1), library.summaries.filterNotNull().drop(1)).debounce(60_000)
                .collect { BackupScheduler.requestAll(this@App) }
        }
    }

    /** Sprachwechsel in den Android-Einstellungen: Texte neu wählen und fertige Texte verwerfen. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val before = Texts.locale
        Texts.use(newConfig.locales[0])
        if (Texts.locale != before) {
            library.forgetLoaded()
            names.wake()
        }
    }

    companion object {
        /** Der Name der App, wie er auch unter dem Symbol steht (res/values/strings.xml, einzige Stelle). */
        val name: String get() = instance.getString(R.string.app_name)

        lateinit var instance: App
            private set
    }
}
