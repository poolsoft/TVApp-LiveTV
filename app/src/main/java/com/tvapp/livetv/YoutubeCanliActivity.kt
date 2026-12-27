package com.tvapp.livetv

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tvapp.livetv.data.TokenSorguSonucu
import com.tvapp.livetv.data.YoutubeAbonelikStore
import com.tvapp.livetv.data.YoutubeCanliTarayici
import com.tvapp.livetv.data.YoutubeCanliYayin
import com.tvapp.livetv.data.YoutubeOAuthIstemci
import com.tvapp.livetv.data.YoutubeTakipKanali
import com.tvapp.livetv.databinding.ActivityYoutubeLiveBinding
import com.tvapp.livetv.web.WebAdminHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Takip edilen YouTube kanallarini ve aktif canli yayinlari tamamen TV uzerinden yonetir.
 */
class YoutubeCanliActivity : AppCompatActivity() {

    private enum class Sekme { CANLI, TAKIP }

    private lateinit var binding: ActivityYoutubeLiveBinding
    private lateinit var store: YoutubeAbonelikStore
    private lateinit var canliAdapter: CanliYayinAdapter
    private lateinit var takipAdapter: TakipKanalAdapter
    private var aktifSekme = Sekme.CANLI
    private var sonKanallar: List<YoutubeTakipKanali> = emptyList()
    private var sonCanlilar: List<YoutubeCanliYayin> = emptyList()
    private var taramaJob: Job? = null
    private var oauthPollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeLiveBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = YoutubeAbonelikStore(this)

        canliAdapter = CanliYayinAdapter(
            onTamEkran = { yayin -> yayiniAc(yayin.videoId, tamEkran = true) },
            onPip = { yayin -> yayiniAc(yayin.videoId, tamEkran = false) },
        )
        takipAdapter = TakipKanalAdapter(
            onSec = { kanal -> tekKanalCanliKontrolEtVeAc(kanal) },
            onSil = { kanal -> kanalSilOnayiAc(kanal) },
        )
        binding.ytLiveRecycler.layoutManager = LinearLayoutManager(this)
        binding.ytLiveRecycler.adapter = canliAdapter

        binding.ytCloseButton.setOnClickListener { finish() }
        binding.ytRefreshButton.setOnClickListener { canlilariTara() }
        binding.ytAddButton.setOnClickListener { kanalEkleDialoguAc() }
        binding.ytGoogleButton.setOnClickListener { googleMenusuAc() }
        binding.ytTabLive.setOnClickListener { sekmeDegistir(Sekme.CANLI) }
        binding.ytTabChannels.setOnClickListener { sekmeDegistir(Sekme.TAKIP) }

        sekmeGorunumunuGuncelle()
        canlilariTara()
    }

    override fun onResume() {
        super.onResume()
        WebAdminHost.aktifActivityKaydet(this)
    }

    override fun onPause() {
        WebAdminHost.aktifActivityTemizle(this)
        super.onPause()
    }

    override fun onDestroy() {
        taramaJob?.cancel()
        oauthPollJob?.cancel()
        super.onDestroy()
    }

    private fun yayiniAc(videoId: String, tamEkran: Boolean) {
        val iletildi = WebAdminHost.youtubePipIstegiGonder(videoId, tamEkran = tamEkran)
        if (!iletildi) {
            Toast.makeText(this, R.string.youtube_live_player_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        finish()
    }

    private fun sekmeDegistir(yeniSekme: Sekme) {
        if (aktifSekme == yeniSekme) return
        aktifSekme = yeniSekme
        sekmeGorunumunuGuncelle()
    }

    private fun sekmeGorunumunuGuncelle() {
        val accent = ContextCompat.getColor(this, R.color.accent)
        val normal = ContextCompat.getColor(this, R.color.text_primary)
        binding.ytTabLive.text = getString(R.string.youtube_live_tab_live, sonCanlilar.size)
        binding.ytTabChannels.text = getString(R.string.youtube_live_tab_channels, sonKanallar.size)

        if (aktifSekme == Sekme.CANLI) {
            binding.ytTabLive.setTextColor(accent)
            binding.ytTabLive.setTypeface(null, Typeface.BOLD)
            binding.ytTabChannels.setTextColor(normal)
            binding.ytTabChannels.setTypeface(null, Typeface.NORMAL)
            binding.ytHintBar.text = getString(R.string.youtube_live_hint_bar)
            binding.ytLiveRecycler.adapter = canliAdapter
            canliAdapter.submitList(sonCanlilar)
            bosDurumGuncelle()
        } else {
            binding.ytTabChannels.setTextColor(accent)
            binding.ytTabChannels.setTypeface(null, Typeface.BOLD)
            binding.ytTabLive.setTextColor(normal)
            binding.ytTabLive.setTypeface(null, Typeface.NORMAL)
            binding.ytHintBar.text = getString(R.string.youtube_live_channels_hint_bar)
            binding.ytLiveRecycler.adapter = takipAdapter
            val canliKanalIdleri = sonCanlilar.map { it.kanalId }.toSet()
            takipAdapter.submitList(sonKanallar, canliKanalIdleri)
            bosDurumGuncelle()
        }
    }

    private fun bosDurumGuncelle() {
        if (binding.ytLoadingBar.visibility == View.VISIBLE) {
            binding.ytEmptyText.visibility = View.GONE
            return
        }
        if (aktifSekme == Sekme.CANLI) {
            if (sonKanallar.isEmpty()) {
                binding.ytEmptyText.visibility = View.VISIBLE
                binding.ytEmptyText.text = getString(R.string.youtube_live_empty_channels)
            } else if (sonCanlilar.isEmpty()) {
                binding.ytEmptyText.visibility = View.VISIBLE
                binding.ytEmptyText.text = getString(R.string.youtube_live_none_active, sonKanallar.size)
            } else {
                binding.ytEmptyText.visibility = View.GONE
            }
        } else {
            if (sonKanallar.isEmpty()) {
                binding.ytEmptyText.visibility = View.VISIBLE
                binding.ytEmptyText.text = getString(R.string.youtube_live_empty_channels)
            } else {
                binding.ytEmptyText.visibility = View.GONE
            }
        }
    }

    private fun canlilariTara() {
        taramaJob?.cancel()
        sonKanallar = store.kanallariOku()
        binding.ytLiveSubtitle.text = getString(R.string.youtube_live_scanning, sonKanallar.size)
        if (sonKanallar.isEmpty()) {
            sonCanlilar = emptyList()
            binding.ytLoadingBar.visibility = View.GONE
            sekmeGorunumunuGuncelle()
            binding.ytAddButton.requestFocus()
            return
        }

        binding.ytLoadingBar.visibility = View.VISIBLE
        binding.ytEmptyText.visibility = View.GONE
        taramaJob = lifecycleScope.launch {
            val canlilar = withContext(Dispatchers.IO) {
                YoutubeCanliTarayici.topluCanliTara(sonKanallar)
            }
            if (isFinishing || isDestroyed) return@launch
            sonCanlilar = canlilar
            binding.ytLoadingBar.visibility = View.GONE
            binding.ytLiveSubtitle.text = getString(
                R.string.youtube_live_subtitle,
                sonKanallar.size,
                canlilar.size,
            )
            sekmeGorunumunuGuncelle()
            if (aktifSekme == Sekme.CANLI && canlilar.isEmpty()) {
                binding.ytRefreshButton.requestFocus()
            } else {
                binding.ytLiveRecycler.post {
                    binding.ytLiveRecycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun tekKanalCanliKontrolEtVeAc(kanal: YoutubeTakipKanali) {
        val mevcutCanli = sonCanlilar.firstOrNull { it.kanalId == kanal.kanalId }
        if (mevcutCanli != null) {
            yayiniAc(mevcutCanli.videoId, tamEkran = true)
            return
        }
        binding.ytLoadingBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val yayin = withContext(Dispatchers.IO) {
                YoutubeCanliTarayici.canliYayinKontrolEt(kanal)
            }
            if (isFinishing || isDestroyed) return@launch
            binding.ytLoadingBar.visibility = View.GONE
            if (yayin != null) {
                yayiniAc(yayin.videoId, tamEkran = true)
            } else {
                Toast.makeText(
                    this@YoutubeCanliActivity,
                    getString(R.string.youtube_live_channel_offline, kanal.ad),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun kanalSilOnayiAc(kanal: YoutubeTakipKanali) {
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.youtube_live_delete_confirm, kanal.ad))
            .setPositiveButton(R.string.delete) { _, _ ->
                store.kanalSil(kanal.kanalId)
                sonKanallar = store.kanallariOku()
                sonCanlilar = sonCanlilar.filterNot { it.kanalId == kanal.kanalId }
                sekmeGorunumunuGuncelle()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun kanalEkleDialoguAc() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val input = EditText(this).apply {
            hint = getString(R.string.web_yt_add_hint)
            setTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_secondary))
            setSingleLine(true)
            setPadding(pad, pad, pad, pad)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.youtube_live_add_channel_title)
            .setView(container)
            .setPositiveButton(R.string.web_yt_add_btn, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            WebAdminHost.odakliInputGuncelle(input)
            input.requestFocus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val girdi = input.text?.toString()?.trim().orEmpty()
                if (girdi.isBlank()) return@setOnClickListener
                dialog.dismiss()
                binding.ytLoadingBar.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val cozulmus = withContext(Dispatchers.IO) {
                        YoutubeCanliTarayici.kanalBilgisiCoz(girdi)
                    }
                    if (isFinishing || isDestroyed) return@launch
                    binding.ytLoadingBar.visibility = View.GONE
                    if (cozulmus == null) {
                        Toast.makeText(
                            this@YoutubeCanliActivity,
                            R.string.youtube_live_channel_not_found,
                            Toast.LENGTH_SHORT,
                        ).show()
                        return@launch
                    }
                    store.kanalEkle(cozulmus)
                    Toast.makeText(
                        this@YoutubeCanliActivity,
                        getString(R.string.youtube_live_channel_added, cozulmus.ad),
                        Toast.LENGTH_SHORT,
                    ).show()
                    canlilariTara()
                }
            }
        }
        dialog.show()
    }

    private fun googleMenusuAc() {
        if (store.oauthBagliMi()) {
            val secenekler = arrayOf(
                getString(R.string.youtube_live_oauth_sync_now),
                getString(R.string.youtube_live_oauth_config_btn),
                getString(R.string.youtube_live_oauth_disconnect),
            )
            AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.youtube_live_google_btn)
                .setItems(secenekler) { _, secim ->
                    when (secim) {
                        0 -> abonelikleriEsitle()
                        1 -> oauthAyarDialoguAc(otomatikBaslat = false)
                        2 -> {
                            store.oauthBaglantiKes()
                            Toast.makeText(this, R.string.youtube_live_oauth_disconnected, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }

        if (!store.oauthYapilandirildiMi()) {
            oauthAyarDialoguAc(otomatikBaslat = true)
            return
        }

        cihazGirisiBaslat()
    }

    private fun oauthAyarDialoguAc(otomatikBaslat: Boolean) {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val aciklama = TextView(this).apply {
            text = getString(R.string.youtube_live_oauth_tv_setup_hint)
            setTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_secondary))
            textSize = 13f
            setPadding(0, 0, 0, pad / 2)
        }
        val idInput = EditText(this).apply {
            hint = "Google OAuth Client ID (TV)"
            setText(store.oauthClientIdOku())
            setTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_secondary))
            setSingleLine(true)
        }
        val secretInput = EditText(this).apply {
            hint = "Client Secret (opsiyonel)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@YoutubeCanliActivity, R.color.text_secondary))
            setSingleLine(true)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(aciklama)
            addView(idInput)
            addView(secretInput)
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.youtube_live_oauth_config_btn)
            .setView(container)
            .setPositiveButton(
                if (otomatikBaslat) R.string.youtube_live_oauth_save_and_connect else R.string.save,
                null,
            )
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            WebAdminHost.odakliInputGuncelle(idInput)
            idInput.requestFocus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val clientId = idInput.text?.toString()?.trim().orEmpty()
                val clientSecret = secretInput.text?.toString()?.trim().orEmpty()
                if (clientId.isBlank()) return@setOnClickListener
                store.oauthAyarKaydet(clientId, clientSecret)
                dialog.dismiss()
                if (otomatikBaslat) {
                    cihazGirisiBaslat()
                } else {
                    Toast.makeText(this, R.string.web_saved_toast, Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialog.show()
    }

    private fun cihazGirisiBaslat() {
        val clientId = store.oauthClientIdOku()
        val clientSecret = store.oauthClientSecretOku()
        lifecycleScope.launch {
            val yanit = runCatching {
                YoutubeOAuthIstemci.cihazKoduIste(clientId)
            }.getOrElse { hata ->
                Toast.makeText(
                    this@YoutubeCanliActivity,
                    getString(R.string.youtube_live_oauth_error, hata.message ?: "Hata"),
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }

            if (isFinishing || isDestroyed) return@launch
            val dialog = AlertDialog.Builder(this@YoutubeCanliActivity, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.youtube_live_oauth_device_title)
                .setMessage(
                    getString(
                        R.string.youtube_live_oauth_device_body,
                        yanit.verificationUrl,
                        yanit.userCode,
                    ),
                )
                .setNegativeButton(R.string.cancel) { _, _ -> oauthPollJob?.cancel() }
                .setOnCancelListener { oauthPollJob?.cancel() }
                .show()

            oauthPollJob?.cancel()
            oauthPollJob = lifecycleScope.launch {
                var beklemeMs = yanit.intervalSec * 1000L
                val bitisMs = System.currentTimeMillis() + yanit.expiresInSec * 1000L
                while (isActive && System.currentTimeMillis() < bitisMs) {
                    delay(beklemeMs)
                    val sonuc = YoutubeOAuthIstemci.tokenSorgula(
                        clientId = clientId,
                        clientSecret = clientSecret,
                        deviceCode = yanit.deviceCode,
                    )
                    when (sonuc) {
                        is TokenSorguSonucu.Basarili -> {
                            store.oauthTokenKaydet(
                                accessToken = sonuc.accessToken,
                                refreshToken = sonuc.refreshToken,
                                expiresInSec = sonuc.expiresInSec,
                            )
                            dialog.dismiss()
                            abonelikleriEsitle()
                            return@launch
                        }
                        TokenSorguSonucu.Bekliyor -> Unit
                        TokenSorguSonucu.Yavasla -> beklemeMs += 3_000L
                        is TokenSorguSonucu.Hata -> {
                            dialog.dismiss()
                            Toast.makeText(
                                this@YoutubeCanliActivity,
                                getString(R.string.youtube_live_oauth_error, sonuc.kod),
                                Toast.LENGTH_LONG,
                            ).show()
                            return@launch
                        }
                    }
                }
            }
        }
    }

    private fun abonelikleriEsitle() {
        binding.ytLoadingBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val sonuc = runCatching {
                val liste = YoutubeOAuthIstemci.gecerliTokenIleAbonelikCek(store)
                store.kanallariBirlestir(liste) to liste.size
            }
            if (isFinishing || isDestroyed) return@launch
            binding.ytLoadingBar.visibility = View.GONE
            sonuc.onSuccess { (eklenen, toplam) ->
                Toast.makeText(
                    this@YoutubeCanliActivity,
                    getString(R.string.youtube_live_oauth_synced, toplam, eklenen),
                    Toast.LENGTH_SHORT,
                ).show()
                canlilariTara()
            }.onFailure { hata ->
                Toast.makeText(
                    this@YoutubeCanliActivity,
                    getString(R.string.youtube_live_oauth_error, hata.message ?: "Hata"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private class CanliYayinAdapter(
        private val onTamEkran: (YoutubeCanliYayin) -> Unit,
        private val onPip: (YoutubeCanliYayin) -> Unit,
    ) : RecyclerView.Adapter<CanliYayinAdapter.YayinViewHolder>() {

        private var ogeler: List<YoutubeCanliYayin> = emptyList()

        fun submitList(yeniListe: List<YoutubeCanliYayin>) {
            ogeler = yeniListe
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): YayinViewHolder {
            val context = parent.context
            val density = context.resources.displayMetrics.density
            val satir = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = false
                background = ContextCompat.getDrawable(context, R.drawable.bg_channel)
                val padH = (16 * density).toInt()
                val padV = (12 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }
            return YayinViewHolder(satir)
        }

        override fun onBindViewHolder(holder: YayinViewHolder, position: Int) {
            holder.bagla(ogeler[position], onTamEkran, onPip)
        }

        override fun getItemCount(): Int = ogeler.size

        class YayinViewHolder(private val kok: LinearLayout) : RecyclerView.ViewHolder(kok) {
            private val rozetView: TextView
            private val kanalView: TextView
            private val baslikView: TextView
            private val ipucuView: TextView

            init {
                val context = kok.context
                val density = context.resources.displayMetrics.density
                rozetView = TextView(context).apply {
                    text = context.getString(R.string.youtube_live_badge)
                    setTextColor(0xFFFF5252.toInt())
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = (14 * density).toInt() }
                }
                val metinKutu = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                kanalView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                }
                baslikView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 13f
                    maxLines = 2
                }
                metinKutu.addView(kanalView)
                metinKutu.addView(baslikView)

                ipucuView = TextView(context).apply {
                    text = context.getString(R.string.youtube_live_row_action_hint)
                    setTextColor(ContextCompat.getColor(context, R.color.accent))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (14 * density).toInt() }
                }

                kok.addView(rozetView)
                kok.addView(metinKutu)
                kok.addView(ipucuView)
            }

            fun bagla(
                yayin: YoutubeCanliYayin,
                onTamEkran: (YoutubeCanliYayin) -> Unit,
                onPip: (YoutubeCanliYayin) -> Unit,
            ) {
                kanalView.text = yayin.kanalAdi
                baslikView.text = yayin.yayinBasligi
                kok.setOnClickListener { onTamEkran(yayin) }
                kok.setOnLongClickListener {
                    onPip(yayin)
                    true
                }
                kok.setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_PROG_GREEN) {
                        onPip(yayin)
                        true
                    } else {
                        false
                    }
                }
            }
        }
    }

    private class TakipKanalAdapter(
        private val onSec: (YoutubeTakipKanali) -> Unit,
        private val onSil: (YoutubeTakipKanali) -> Unit,
    ) : RecyclerView.Adapter<TakipKanalAdapter.KanalViewHolder>() {

        private var ogeler: List<YoutubeTakipKanali> = emptyList()
        private var canliIdler: Set<String> = emptySet()

        fun submitList(yeniListe: List<YoutubeTakipKanali>, canliKanalIdleri: Set<String>) {
            ogeler = yeniListe
            canliIdler = canliKanalIdleri
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): KanalViewHolder {
            val context = parent.context
            val density = context.resources.displayMetrics.density
            val satir = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = false
                background = ContextCompat.getDrawable(context, R.drawable.bg_channel)
                val padH = (16 * density).toInt()
                val padV = (12 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }
            return KanalViewHolder(satir)
        }

        override fun onBindViewHolder(holder: KanalViewHolder, position: Int) {
            val kanal = ogeler[position]
            holder.bagla(kanal, canliIdler.contains(kanal.kanalId), onSec, onSil)
        }

        override fun getItemCount(): Int = ogeler.size

        class KanalViewHolder(private val kok: LinearLayout) : RecyclerView.ViewHolder(kok) {
            private val adView: TextView
            private val altView: TextView
            private val durumView: TextView

            init {
                val context = kok.context
                val density = context.resources.displayMetrics.density
                val metinKutu = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                adView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                }
                altView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 12f
                    maxLines = 1
                }
                metinKutu.addView(adView)
                metinKutu.addView(altView)

                durumView = TextView(context).apply {
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (14 * density).toInt() }
                }

                kok.addView(metinKutu)
                kok.addView(durumView)
            }

            fun bagla(
                kanal: YoutubeTakipKanali,
                canliMi: Boolean,
                onSec: (YoutubeTakipKanali) -> Unit,
                onSil: (YoutubeTakipKanali) -> Unit,
            ) {
                val context = kok.context
                adView.text = kanal.ad
                altView.text = if (kanal.handle.isNotBlank()) "${kanal.handle} · ${kanal.kanalId}" else kanal.kanalId
                if (canliMi) {
                    durumView.text = context.getString(R.string.youtube_live_badge)
                    durumView.setTextColor(0xFFFF5252.toInt())
                } else {
                    durumView.text = context.getString(R.string.youtube_live_channel_idle_hint)
                    durumView.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                }
                kok.setOnClickListener { onSec(kanal) }
                kok.setOnLongClickListener {
                    onSil(kanal)
                    true
                }
            }
        }
    }
}
