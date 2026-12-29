package com.tvapp.livetv.web

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.tvapp.livetv.R
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.settings.WebAdminPreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Uygulama acik kaldigi surece yerel agda surekli web yonetim sunucusunu yonetir.
 */
object WebAdminHost {
    internal val operationGate = IptvOperationGate()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val veriDegisimDinleyicileri = CopyOnWriteArrayList<() -> Unit>()
    private val oynatmaIstekDinleyicileri = CopyOnWriteArrayList<(String) -> Unit>()
    private val pipIstekDinleyicileri = CopyOnWriteArrayList<(String) -> Unit>()
    private val kumandaIstekDinleyicileri = CopyOnWriteArrayList<(Int, Boolean) -> Unit>()
    data class YoutubeOynatmaIstegi(
        val videoId: String?,
        val tamEkran: Boolean = false,
        val baslik: String = "",
        val kanalAdi: String = "",
        val logoUrl: String = "",
    )

    private val youtubePipDinleyicileri = CopyOnWriteArrayList<(YoutubeOynatmaIstegi) -> Unit>()
    private var aktifActivityRef: WeakReference<Activity>? = null
    private var sonOdakliInputRef: WeakReference<EditText>? = null
    @Volatile var canliDurumSaglayici: (() -> CanliOynatmaDurumu)? = null
    private var pendingStartedCallbacks = CopyOnWriteArrayList<(Pair<String, String>?) -> Unit>()
    private var webManager: IptvWebManager? = null
    private var startJob: Job? = null
    private var yenidenDenemeJob: Job? = null
    private var agIzleyiciKayitli = false
    private var ardisikHataSayisi = 0
    private var activeUrl: String? = null
    private var activeCode: String? = null
    private var lastMessage: String = ""
    private var uiListener: ((busy: Boolean, message: String, changed: Boolean) -> Unit)? = null

    fun startIfEnabled(context: Context) {
        val appContext = context.applicationContext
        agIzleyiciyiKaydet(appContext)
        ensureRunningIfEnabled(appContext)
    }

    fun ensureRunningIfEnabled(context: Context) {
        val appContext = context.applicationContext
        if (!WebAdminPreferencesStore(appContext).alwaysOnEnabled) return
        if (webManager?.isAlive() == true || startJob?.isActive == true) return
        if (webManager != null) {
            stopPersistentInternal()
        }
        startPersistent(appContext)
    }

    private fun agIzleyiciyiKaydet(appContext: Context) {
        if (agIzleyiciKayitli) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    appScope.launch {
                        delay(800L)
                        ensureRunningIfEnabled(appContext)
                    }
                }
            })
            agIzleyiciKayitli = true
        }
    }

    fun startPersistent(
        context: Context,
        onStarted: ((Pair<String, String>?) -> Unit)? = null,
    ) {
        val existing = activeSession()
        if (existing != null) {
            onStarted?.invoke(existing)
            return
        }
        val appContext = context.applicationContext
        if (onStarted != null) pendingStartedCallbacks.add(onStarted)
        runCatching {
            WebAdminForegroundService.start(appContext)
        }.onFailure {
            startPersistentInternal(appContext)
        }
    }

    internal fun startPersistentInternal(context: Context) {
        val existing = activeSession()
        if (existing != null) {
            notifyStartedCallbacks(existing)
            return
        }
        if (startJob?.isActive == true) {
            return
        }
        val appContext = context.applicationContext
        val manager = IptvWebManager(
            context = appContext,
            scope = appScope,
            operationGate = operationGate,
            enableTimeout = false,
            onState = { busy, message, changed ->
                lastMessage = message
                uiListener?.invoke(busy, message, changed)
            },
            onExpired = {
                stopPersistent(appContext)
            },
        )
        webManager = manager
        lastMessage = appContext.getString(R.string.web_ready)
        startJob = appScope.launch {
            try {
                val session = manager.start()
                ardisikHataSayisi = 0
                yenidenDenemeJob?.cancel()
                activeUrl = session.first
                activeCode = session.second
                notifyStartedCallbacks(session)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                CrashReportStore(appContext).recordDebug(
                    "WEB_ADMIN_PERSISTENT_FAILURE | ${error.javaClass.simpleName}: ${error.message}",
                )
                stopPersistentInternal()
                notifyStartedCallbacks(null)
                yenidenBaslatmaPlanla(appContext)
            }
        }
    }

    private fun yenidenBaslatmaPlanla(appContext: Context) {
        if (!WebAdminPreferencesStore(appContext).alwaysOnEnabled) return
        yenidenDenemeJob?.cancel()
        val beklemeMs = when (++ardisikHataSayisi) {
            1 -> 5_000L
            2 -> 15_000L
            else -> 30_000L
        }
        yenidenDenemeJob = appScope.launch {
            delay(beklemeMs)
            ensureRunningIfEnabled(appContext)
        }
    }

    private fun notifyStartedCallbacks(session: Pair<String, String>?) {
        val callbacks = pendingStartedCallbacks.toList()
        pendingStartedCallbacks.clear()
        callbacks.forEach { cb -> runCatching { cb(session) } }
    }

    fun stopPersistent(context: Context? = null) {
        if (context != null) {
            runCatching { WebAdminForegroundService.stop(context) }
        }
        stopPersistentInternal()
    }

    internal fun stopPersistentInternal() {
        startJob?.cancel()
        startJob = null
        yenidenDenemeJob?.cancel()
        yenidenDenemeJob = null
        webManager?.stop()
        webManager = null
        activeUrl = null
        activeCode = null
        lastMessage = ""
        pendingStartedCallbacks.clear()
    }

    fun activeSession(): Pair<String, String>? {
        val managerSession = webManager?.currentSession()
        if (managerSession != null) return managerSession
        val url = activeUrl ?: return null
        val code = activeCode ?: return null
        return url to code
    }

    fun isRunning(): Boolean = webManager != null

    fun latestMessage(): String = lastMessage

    fun setUiListener(listener: ((busy: Boolean, message: String, changed: Boolean) -> Unit)?) {
        uiListener = listener
    }

    fun veriDegisimDinleyicisiEkle(dinleyici: () -> Unit) {
        veriDegisimDinleyicileri.addIfAbsent(dinleyici)
    }

    fun veriDegisimDinleyicisiKaldir(dinleyici: () -> Unit) {
        veriDegisimDinleyicileri.remove(dinleyici)
    }

    fun veriDegisikligiBildir() {
        veriDegisimDinleyicileri.forEach { dinleyici ->
            runCatching { dinleyici() }
        }
    }

    fun oynatmaDinleyicisiEkle(dinleyici: (String) -> Unit) {
        oynatmaIstekDinleyicileri.addIfAbsent(dinleyici)
    }

    fun oynatmaDinleyicisiKaldir(dinleyici: (String) -> Unit) {
        oynatmaIstekDinleyicileri.remove(dinleyici)
    }

    fun kanalOynatmaIstegiGonder(sourceKey: String): Boolean {
        if (sourceKey.isBlank() || oynatmaIstekDinleyicileri.isEmpty()) return false
        oynatmaIstekDinleyicileri.forEach { dinleyici ->
            runCatching { dinleyici(sourceKey) }
        }
        return true
    }

    fun pipOynatmaDinleyicisiEkle(dinleyici: (String) -> Unit) {
        pipIstekDinleyicileri.addIfAbsent(dinleyici)
    }

    fun pipOynatmaDinleyicisiKaldir(dinleyici: (String) -> Unit) {
        pipIstekDinleyicileri.remove(dinleyici)
    }

    fun pipOynatmaIstegiGonder(sourceKey: String): Boolean {
        if (sourceKey.isBlank() || pipIstekDinleyicileri.isEmpty()) return false
        pipIstekDinleyicileri.forEach { dinleyici ->
            runCatching { dinleyici(sourceKey) }
        }
        return true
    }

    fun kumandaTusuDinleyicisiEkle(dinleyici: (Int, Boolean) -> Unit) {
        kumandaIstekDinleyicileri.addIfAbsent(dinleyici)
    }

    fun kumandaTusuDinleyicisiKaldir(dinleyici: (Int, Boolean) -> Unit) {
        kumandaIstekDinleyicileri.remove(dinleyici)
    }

    fun kumandaTusuIstegiGonder(keyCode: Int, longPress: Boolean): Boolean {
        if (kumandaIstekDinleyicileri.isEmpty()) return false
        kumandaIstekDinleyicileri.forEach { dinleyici ->
            runCatching { dinleyici(keyCode, longPress) }
        }
        return true
    }

    fun youtubePipDinleyicisiEkle(dinleyici: (YoutubeOynatmaIstegi) -> Unit) {
        youtubePipDinleyicileri.addIfAbsent(dinleyici)
    }

    fun youtubePipDinleyicisiKaldir(dinleyici: (YoutubeOynatmaIstegi) -> Unit) {
        youtubePipDinleyicileri.remove(dinleyici)
    }

    fun youtubePipIstegiGonder(
        videoId: String?,
        tamEkran: Boolean = false,
        baslik: String = "",
        kanalAdi: String = "",
        logoUrl: String = "",
    ): Boolean {
        if (youtubePipDinleyicileri.isEmpty()) return false
        val istek = YoutubeOynatmaIstegi(
            videoId = videoId,
            tamEkran = tamEkran,
            baslik = baslik,
            kanalAdi = kanalAdi,
            logoUrl = logoUrl,
        )
        youtubePipDinleyicileri.forEach { dinleyici ->
            runCatching { dinleyici(istek) }
        }
        return true
    }

    fun aktifActivityKaydet(activity: Activity) {
        aktifActivityRef = WeakReference(activity)
        odakliInputGuncelle(activity.currentFocus)
    }

    fun aktifActivityTemizle(activity: Activity) {
        if (aktifActivityRef?.get() === activity) {
            aktifActivityRef = null
        }
    }

    fun odakliInputGuncelle(view: View?) {
        if (view is EditText && view.isEnabled) {
            sonOdakliInputRef = WeakReference(view)
        }
    }

    fun aktifInputaMetinGonder(
        metin: String,
        temizle: Boolean,
        enterGonder: Boolean,
    ): Boolean {
        val islem: () -> Boolean = {
            val hedef = enUsttekiEditTextBul()
            if (hedef == null) {
                false
            } else {
                runCatching {
                    if (!hedef.hasFocus()) hedef.requestFocus()
                    if (temizle) {
                        hedef.setText(metin)
                    } else {
                        hedef.append(metin)
                    }
                    hedef.setSelection(hedef.text?.length ?: 0)
                    if (enterGonder) {
                        hedef.onEditorAction(EditorInfo.IME_ACTION_DONE)
                        hedef.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                        hedef.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    }
                    true
                }.getOrDefault(false)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return islem()
        }
        var sonuc = false
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                sonuc = islem()
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(1_500L, TimeUnit.MILLISECONDS) }
        return sonuc
    }

    private fun enUsttekiEditTextBul(): EditText? {
        val pencereler = runCatching { WindowInspector.getGlobalWindowViews() }
            .getOrDefault(emptyList())
        for (pencere in pencereler.asReversed()) {
            if (!pencere.isShown) continue
            val odakli = pencere.findFocus() as? EditText
            if (odakli != null && odakli.isEnabled && odakli.isShown) return odakli
        }
        for (pencere in pencereler.asReversed()) {
            if (!pencere.isShown) continue
            val ilk = ilkGorunurEditTextBul(pencere)
            if (ilk != null) return ilk
        }
        return (aktifActivityRef?.get()?.currentFocus as? EditText)?.takeIf { it.isEnabled && it.isShown }
            ?: sonOdakliInputRef?.get()?.takeIf { it.isAttachedToWindow && it.isShown && it.isEnabled }
    }

    private fun ilkGorunurEditTextBul(kok: View): EditText? {
        if (!kok.isShown) return null
        if (kok is EditText && kok.isEnabled) return kok
        if (kok is ViewGroup) {
            for (i in 0 until kok.childCount) {
                ilkGorunurEditTextBul(kok.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    fun canliDurumOku(): CanliOynatmaDurumu =
        runCatching { canliDurumSaglayici?.invoke() }.getOrNull() ?: CanliOynatmaDurumu()

    data class CanliOynatmaDurumu(
        val kanalAdi: String = "",
        val kanalNo: String = "",
        val programAdi: String = "",
        val pipAktif: Boolean = false,
        val pipKanalAdi: String = "",
        val pipSesAktif: Boolean = false,
        val multiViewAktif: Boolean = false,
    )
}
