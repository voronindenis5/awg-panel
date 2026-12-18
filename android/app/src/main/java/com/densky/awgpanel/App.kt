package com.densky.awgpanel

import android.app.Application
import android.content.Context
import com.densky.awgpanel.data.AppContainer
import com.densky.awgpanel.util.AmneziaImport
import java.io.File

class App : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // A .conf written for AmneziaVPN holds the client's private key: none of them may
        // outlive the session it was written in.
        File(cacheDir, AmneziaImport.CONFIGS_DIR).deleteRecursively()
        container.warmUp()
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as App).container
