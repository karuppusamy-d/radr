package com.radr.app

import android.app.Application
import android.content.Context
import com.radr.app.di.AppContainer

open class RadrApplication : Application() {

    val container: AppContainer by lazy { createContainer() }

    // Tests replace GPS, routing and the watch link here.
    protected open fun createContainer(): AppContainer = AppContainer(this)

    override fun onCreate() {
        super.onCreate()
        container.statePublisher.start()
    }
}

val Context.appContainer: AppContainer get() = (applicationContext as RadrApplication).container
