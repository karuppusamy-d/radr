package net.techbuz.ridehud

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import net.techbuz.ridehud.di.AppContainer
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.navigation.RideNotifications

open class RideHudApplication : Application() {

    val container: AppContainer by lazy { createContainer() }

    // Tests replace GPS, routing and the watch link here.
    protected open fun createContainer(): AppContainer = AppContainer(this)

    override fun attachBaseContext(base: Context) {
        AppLocales.syncFromSystem(base)
        super.attachBaseContext(base)
    }

    override fun onCreate() {
        super.onCreate()
        AppLocales.syncFromSystem(this)
        container.statePublisher.start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocales.syncFromSystem(this)
        RideNotifications(AppLocales.localizedContext(this)).ensureChannels()
    }
}

val Context.appContainer: AppContainer get() = (applicationContext as RideHudApplication).container
