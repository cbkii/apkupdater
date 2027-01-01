package com.apkupdater.application

import com.apkupdater.tracked.Policies

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.apkupdater.di.mainModule
import com.apkupdater.util.AppJournal
import com.apkupdater.util.CrashHandler
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.context.startKoin

class App : Application(), ImageLoaderFactory, KoinComponent {

	override fun onCreate() {
		super.onCreate()
		Policies.init(this)

		CrashHandler.install(this)
		AppJournal.init(this)

		startKoin {
			androidLogger()
			androidContext(this@App)
			modules(mainModule)
		}
        Policies.configure(this,get())
	}

	override fun newImageLoader() = ImageLoader
		.Builder(this)
		.okHttpClient(get<OkHttpClient>())
		//.logger(DebugLogger())
		.build()

}
