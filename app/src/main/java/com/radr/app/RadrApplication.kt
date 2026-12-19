package com.radr.app

import android.app.Application
import android.content.Context
import com.radr.app.di.AppContainer

class RadrApplication : Application() {

    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container.statePublisher.start()
    }
}

val Context.appContainer: AppContainer get() = (applicationContext as RadrApplication).container
