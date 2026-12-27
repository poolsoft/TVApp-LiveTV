package com.tvapp.livetv

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.diagnostics.MainThreadGuard
import com.tvapp.livetv.settings.AppLanguage
import com.tvapp.livetv.settings.AppLanguageStore
import com.tvapp.livetv.tifinput.IptvInputSyncScheduler
import com.tvapp.livetv.web.WebAdminHost
import java.util.WeakHashMap

class TvAppApplication : Application() {
    private val odakDinleyicileri = WeakHashMap<Activity, ViewTreeObserver.OnGlobalFocusChangeListener>()

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) {
                WebAdminHost.aktifActivityKaydet(activity)
                val observer = activity.window?.decorView?.viewTreeObserver ?: return
                if (!odakDinleyicileri.containsKey(activity) && observer.isAlive) {
                    val dinleyici = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
                        WebAdminHost.odakliInputGuncelle(newFocus)
                    }
                    observer.addOnGlobalFocusChangeListener(dinleyici)
                    odakDinleyicileri[activity] = dinleyici
                }
            }

            override fun onActivityPaused(activity: Activity) {
                WebAdminHost.aktifActivityTemizle(activity)
                val dinleyici = odakDinleyicileri.remove(activity) ?: return
                val observer = activity.window?.decorView?.viewTreeObserver ?: return
                if (observer.isAlive) observer.removeOnGlobalFocusChangeListener(dinleyici)
            }

            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                odakDinleyicileri.remove(activity)
            }
        })
        val language = AppLanguageStore(this).load()
        if (language != AppLanguage.SYSTEM) {
            AppCompatDelegate.setApplicationLocales(
                LocaleListCompat.forLanguageTags(language.languageTag),
            )
        }
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val reportStore = CrashReportStore(this)
        reportStore.recordDebug("APPLICATION_START | process=${android.os.Process.myPid()}")
        // DEBUGLOG-001: ayiklama gunlugu kapali bile olsa birikmis eski gunlukler temizlenir.
        reportStore.ensureRetentionSweep()
        MainThreadGuard.install(reportStore)
        IptvInputSyncScheduler.schedulePeriodic(this)
        WebAdminHost.startIfEnabled(this)
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (thread.name == "FinalizerWatchdogDaemon" && error is java.util.concurrent.TimeoutException) {
                runCatching {
                    reportStore.recordException("FINALIZER_WATCHDOG_TIMEOUT_SUPPRESSED | ${error.message}")
                }
                return@setDefaultUncaughtExceptionHandler
            }
            runCatching { reportStore.recordCrash(thread, error) }
            previousHandler?.uncaughtException(thread, error)
        }
    }
}
