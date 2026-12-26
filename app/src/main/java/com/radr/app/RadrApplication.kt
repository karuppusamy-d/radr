package com.radr.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.radr.app.di.AppContainer
import com.radr.app.i18n.AppLocales
import com.radr.app.navigation.RideNotifications

open class RadrApplication : Application() {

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

val Context.appContainer: AppContainer get() = (applicationContext as RadrApplication).container
