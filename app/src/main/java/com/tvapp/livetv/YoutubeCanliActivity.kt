package com.tvapp.livetv

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import coil.transform.RoundedCornersTransformation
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
 * Sol sutunda abonelikler, sag sutunda canli yayinlar olacak sekilde kota dostu ve gorselli TV ekrani.
 */
class YoutubeCanliActivity : AppCompatActivity() {

    private lateinit var binding: ActivityYoutubeLiveBinding
    private lateinit var store: YoutubeAbonelikStore
    private lateinit var abonelikAdapter: AbonelikAdapter
    private lateinit var canliAdapter: CanliYayinAdapter
    private var sonKanallar: List<YoutubeTakipKanali> = emptyList()
    private var sonCanlilar: List<YoutubeCanliYayin> = emptyList()
    private var taramaJob: Job? = null
    private var oauthPollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeLiveBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = YoutubeAbonelikStore(this)

        abonelikAdapter = AbonelikAdapter(
            onSec = { kanal -> tekKanalCanliKontrolEtVeAc(kanal) },
            onUzunBas = { kanal -> kanalBaglamMenusuAc(kanal) },
            onOdak = { binding.ytHintBar.text = getString(R.string.youtube_live_left_hint_bar) },
        )
        canliAdapter = CanliYayinAdapter(
            onTamEkran = { yayin -> yayiniAc(yayin, tamEkran = true) },
            onPip = { yayin -> yayiniAc(yayin, tamEkran = false) },
            onOdak = { binding.ytHintBar.text = getString(R.string.youtube_live_right_hint_bar) },
        )

        binding.ytChannelsRecycler.layoutManager = LinearLayoutManager(this)
        binding.ytChannelsRecycler.itemAnimator = null
        binding.ytChannelsRecycler.adapter = abonelikAdapter
        binding.ytLiveRecycler.layoutManager = LinearLayoutManager(this)
        binding.ytLiveRecycler.itemAnimator = null
        binding.ytLiveRecycler.adapter = canliAdapter

        binding.ytCloseButton.setOnClickListener { finish() }
        binding.ytRefreshButton.setOnClickListener { favorileriTara() }
        binding.ytAddButton.setOnClickListener { kanalEkleDialoguAc() }
        binding.ytGoogleButton.setOnClickListener { googleMenusuAc() }

        ekraniIlklendir()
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

    private fun ekraniIlklendir() {
        sonKanallar = store.kanallariOku()
        sonCanlilar = if (YoutubeCanliTarayici.onbellekGecerliMi()) {
            YoutubeCanliTarayici.onbellekYayinlariOku()
        } else {
            emptyList()
        }
        listeleriGuncelle()
        binding.ytLiveSubtitle.text = getString(
            R.string.youtube_live_ready_subtitle,
            sonKanallar.size,
            sonCanlilar.size,
        )
        ilkOdagiVer()
    }

    private fun listeleriGuncelle(solSirayiKoru: Boolean = false) {
        val canliMap = sonCanlilar.associateBy { it.kanalId }
        val kanalLogolari = sonKanallar.associate { it.kanalId to it.logoUrl }

        binding.ytLeftHeader.text = getString(R.string.youtube_live_left_header, sonKanallar.size)
        binding.ytRightHeader.text = getString(R.string.youtube_live_right_header, sonCanlilar.size)

        if (solSirayiKoru && abonelikAdapter.itemCount > 0) {
            abonelikAdapter.canliIdleriGuncelle(canliMap.keys)
        } else {
            val siraliKanallar = sonKanallar.sortedWith(
                compareByDescending<YoutubeTakipKanali> { canliMap.containsKey(it.kanalId) }
                    .thenByDescending { it.favori }
                    .thenBy { it.ad.lowercase() },
            )
            abonelikAdapter.submitList(siraliKanallar, canliMap.keys)
        }
        canliAdapter.submitList(sonCanlilar, kanalLogolari)

        binding.ytLeftEmpty.visibility = if (sonKanallar.isEmpty()) View.VISIBLE else View.GONE
        if (binding.ytLoadingBar.visibility == View.VISIBLE) {
            binding.ytEmptyText.visibility = View.GONE
        } else if (sonCanlilar.isEmpty()) {
            binding.ytEmptyText.visibility = View.VISIBLE
            binding.ytEmptyText.text = if (sonKanallar.isEmpty()) {
                getString(R.string.youtube_live_empty_channels)
            } else {
                getString(R.string.youtube_live_smart_scan_info, sonKanallar.size)
            }
        } else {
            binding.ytEmptyText.visibility = View.GONE
        }
    }

    private fun ilkOdagiVer() {
        if (sonCanlilar.isNotEmpty()) {
            binding.ytLiveRecycler.post {
                binding.ytLiveRecycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        } else if (sonKanallar.isNotEmpty()) {
            binding.ytChannelsRecycler.post {
                binding.ytChannelsRecycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        } else {
            binding.ytAddButton.requestFocus()
        }
    }

    private fun favorileriTara() {
        sonKanallar = store.kanallariOku()
        val favoriler = sonKanallar.filter { it.favori }
        if (favoriler.isEmpty()) {
            Toast.makeText(this, R.string.youtube_live_no_favorites_toast, Toast.LENGTH_LONG).show()
            return
        }
        taramaJob?.cancel()
        binding.ytLiveSubtitle.text = getString(R.string.youtube_live_scanning, favoriler.size)
        binding.ytLoadingBar.visibility = View.VISIBLE
        binding.ytEmptyText.visibility = View.GONE

        taramaJob = lifecycleScope.launch {
            val canlilar = withContext(Dispatchers.IO) {
                YoutubeCanliTarayici.topluCanliTara(favoriler)
            }
            if (isFinishing || isDestroyed) return@launch
            YoutubeCanliTarayici.onbellekGuncelle(yayinlar = canlilar, tamDegistir = false)
            sonCanlilar = YoutubeCanliTarayici.onbellekYayinlariOku()
            binding.ytLoadingBar.visibility = View.GONE
            binding.ytLiveSubtitle.text = getString(
                R.string.youtube_live_subtitle,
                favoriler.size,
                sonCanlilar.size,
            )
            listeleriGuncelle(solSirayiKoru = true)
        }
    }

    private fun tekKanalCanliKontrolEtVeAc(kanal: YoutubeTakipKanali) {
        val mevcutCanli = sonCanlilar.firstOrNull { it.kanalId == kanal.kanalId }
        if (mevcutCanli != null) {
            listeleriGuncelle(solSirayiKoru = true)
            binding.ytLiveSubtitle.text = getString(
                R.string.youtube_live_ready_subtitle,
                sonKanallar.size,
                sonCanlilar.size,
            )
            return
        }
        binding.ytLoadingBar.visibility = View.VISIBLE
        binding.ytEmptyText.visibility = View.GONE
        lifecycleScope.launch {
            val yayin = withContext(Dispatchers.IO) {
                YoutubeCanliTarayici.canliYayinKontrolEt(kanal)
            }
            if (isFinishing || isDestroyed) return@launch
            binding.ytLoadingBar.visibility = View.GONE
            YoutubeCanliTarayici.onbellekTekKanalGuncelle(kanal.kanalId, yayin)
            sonCanlilar = YoutubeCanliTarayici.onbellekYayinlariOku()
            listeleriGuncelle(solSirayiKoru = true)
            binding.ytLiveSubtitle.text = getString(
                R.string.youtube_live_ready_subtitle,
                sonKanallar.size,
                sonCanlilar.size,
            )
            if (yayin == null) {
                Toast.makeText(
                    this@YoutubeCanliActivity,
                    getString(R.string.youtube_live_channel_offline, kanal.ad),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            // Odak sol listedeki ayni kanalda kalir; kullanici isterse sag okla canli yayina gecer.
            if (currentFocus == null || !binding.ytChannelsRecycler.hasFocus()) {
                binding.ytChannelsRecycler.post {
                    binding.ytChannelsRecycler.findViewHolderForItemId(kanal.kanalId.hashCode().toLong())
                        ?.itemView
                        ?.requestFocus()
                }
            }
        }
    }

    private fun kanalBaglamMenusuAc(kanal: YoutubeTakipKanali) {
        val favEtiket = if (kanal.favori) {
            getString(R.string.youtube_live_fav_remove)
        } else {
            getString(R.string.youtube_live_fav_add)
        }
        val secenekler = arrayOf(
            favEtiket,
            getString(R.string.youtube_live_check_now),
            getString(R.string.delete),
        )
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(kanal.ad)
            .setItems(secenekler) { _, secim ->
                when (secim) {
                    0 -> {
                        store.favoriDegistir(kanal.kanalId)
                        sonKanallar = store.kanallariOku()
                        listeleriGuncelle()
                    }
                    1 -> tekKanalCanliKontrolEtVeAc(kanal)
                    2 -> kanalSilOnayiAc(kanal)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun kanalSilOnayiAc(kanal: YoutubeTakipKanali) {
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.youtube_live_delete_confirm, kanal.ad))
            .setPositiveButton(R.string.delete) { _, _ ->
                store.kanalSil(kanal.kanalId)
                YoutubeCanliTarayici.onbellekTekKanalGuncelle(kanal.kanalId, null)
                sonKanallar = store.kanallariOku()
                sonCanlilar = YoutubeCanliTarayici.onbellekYayinlariOku()
                listeleriGuncelle()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun yayiniAc(yayin: YoutubeCanliYayin, tamEkran: Boolean) {
        val logoUrl = sonKanallar.firstOrNull { it.kanalId == yayin.kanalId }?.logoUrl.orEmpty()
        val iletildi = WebAdminHost.youtubePipIstegiGonder(
            videoId = yayin.videoId,
            tamEkran = tamEkran,
            baslik = yayin.yayinBasligi,
            kanalAdi = yayin.kanalAdi,
            logoUrl = logoUrl,
        )
        if (!iletildi) {
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_YOUTUBE_VIDEO_ID, yayin.videoId)
                putExtra(MainActivity.EXTRA_YOUTUBE_FULLSCREEN, tamEkran)
                putExtra(MainActivity.EXTRA_YOUTUBE_TITLE, yayin.yayinBasligi)
                putExtra(MainActivity.EXTRA_YOUTUBE_CHANNEL, yayin.kanalAdi)
                putExtra(MainActivity.EXTRA_YOUTUBE_LOGO, logoUrl)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
        }
        finish()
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
                    store.kanalEkle(cozulmus.copy(favori = true))
                    Toast.makeText(
                        this@YoutubeCanliActivity,
                        getString(R.string.youtube_live_channel_added, cozulmus.ad),
                        Toast.LENGTH_SHORT,
                    ).show()
                    sonKanallar = store.kanallariOku()
                    tekKanalCanliKontrolEtVeAc(cozulmus)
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
                ekraniIlklendir()
            }.onFailure { hata ->
                Toast.makeText(
                    this@YoutubeCanliActivity,
                    getString(R.string.youtube_live_oauth_error, hata.message ?: "Hata"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private class AbonelikAdapter(
        private val onSec: (YoutubeTakipKanali) -> Unit,
        private val onUzunBas: (YoutubeTakipKanali) -> Unit,
        private val onOdak: () -> Unit,
    ) : RecyclerView.Adapter<AbonelikAdapter.KanalViewHolder>() {

        private var ogeler: List<YoutubeTakipKanali> = emptyList()
        private var canliIdler: Set<String> = emptySet()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = ogeler[position].kanalId.hashCode().toLong()

        fun canliIdleriGuncelle(yeniCanliIdler: Set<String>) {
            val eski = canliIdler
            canliIdler = yeniCanliIdler
            ogeler.forEachIndexed { index, kanal ->
                if (eski.contains(kanal.kanalId) != yeniCanliIdler.contains(kanal.kanalId)) {
                    notifyItemChanged(index)
                }
            }
        }

        fun submitList(yeniListe: List<YoutubeTakipKanali>, canliKanalIdleri: Set<String>) {
            if (ogeler.size == yeniListe.size && ogeler.map { it.kanalId } == yeniListe.map { it.kanalId }) {
                val eskiOgeler = ogeler
                val eskiCanli = canliIdler
                ogeler = yeniListe
                canliIdler = canliKanalIdleri
                for (i in yeniListe.indices) {
                    if (eskiOgeler[i] != yeniListe[i] || eskiCanli.contains(yeniListe[i].kanalId) != canliKanalIdleri.contains(yeniListe[i].kanalId)) {
                        notifyItemChanged(i)
                    }
                }
                return
            }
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
                val padH = (12 * density).toInt()
                val padV = (9 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (6 * density).toInt()
                }
            }
            return KanalViewHolder(satir)
        }

        override fun onBindViewHolder(holder: KanalViewHolder, position: Int) {
            val kanal = ogeler[position]
            holder.bagla(kanal, canliIdler.contains(kanal.kanalId), onSec, onUzunBas, onOdak)
        }

        override fun getItemCount(): Int = ogeler.size

        class KanalViewHolder(private val kok: LinearLayout) : RecyclerView.ViewHolder(kok) {
            private val avatarView: ImageView
            private val adView: TextView
            private val altView: TextView
            private val rozetView: TextView

            init {
                val context = kok.context
                val density = context.resources.displayMetrics.density
                val avatarSize = (36 * density).toInt()
                avatarView = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                        marginEnd = (10 * density).toInt()
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }

                val metinKutu = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                adView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                altView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                metinKutu.addView(adView)
                metinKutu.addView(altView)

                rozetView = TextView(context).apply {
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (8 * density).toInt() }
                }

                kok.addView(avatarView)
                kok.addView(metinKutu)
                kok.addView(rozetView)
            }

            fun bagla(
                kanal: YoutubeTakipKanali,
                canliMi: Boolean,
                onSec: (YoutubeTakipKanali) -> Unit,
                onUzunBas: (YoutubeTakipKanali) -> Unit,
                onOdak: () -> Unit,
            ) {
                avatarView.load(kanal.logoUrl.ifBlank { null }) {
                    crossfade(true)
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.ic_live)
                    error(R.drawable.ic_live)
                }
                adView.text = kanal.ad
                altView.text = when {
                    canliMi -> kok.context.getString(R.string.youtube_live_badge)
                    kanal.handle.isNotBlank() -> kanal.handle
                    else -> kanal.kanalId
                }
                altView.setTextColor(
                    if (canliMi) 0xFFFF5252.toInt()
                    else ContextCompat.getColor(kok.context, R.color.text_secondary),
                )

                val simgeler = buildString {
                    if (kanal.favori) append("★")
                    if (canliMi) {
                        if (isNotEmpty()) append(" ")
                        append("●")
                    }
                }
                rozetView.text = simgeler
                rozetView.setTextColor(if (canliMi) 0xFFFF5252.toInt() else 0xFFFFD54F.toInt())

                kok.setOnClickListener { onSec(kanal) }
                kok.setOnLongClickListener {
                    onUzunBas(kanal)
                    true
                }
                kok.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) onOdak()
                }
            }
        }
    }

    private class CanliYayinAdapter(
        private val onTamEkran: (YoutubeCanliYayin) -> Unit,
        private val onPip: (YoutubeCanliYayin) -> Unit,
        private val onOdak: () -> Unit,
    ) : RecyclerView.Adapter<CanliYayinAdapter.YayinViewHolder>() {

        private var ogeler: List<YoutubeCanliYayin> = emptyList()
        private var kanalLogolari: Map<String, String> = emptyMap()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = ogeler[position].videoId.hashCode().toLong()

        fun submitList(yeniListe: List<YoutubeCanliYayin>, logolar: Map<String, String>) {
            ogeler = yeniListe
            kanalLogolari = logolar
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): YayinViewHolder {
            val context = parent.context
            val density = context.resources.displayMetrics.density
            val kart = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = false
                background = ContextCompat.getDrawable(context, R.drawable.bg_hub_card)
                val pad = (10 * density).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }
            return YayinViewHolder(kart)
        }

        override fun onBindViewHolder(holder: YayinViewHolder, position: Int) {
            val yayin = ogeler[position]
            holder.bagla(yayin, kanalLogolari[yayin.kanalId].orEmpty(), onTamEkran, onPip, onOdak)
        }

        override fun getItemCount(): Int = ogeler.size

        class YayinViewHolder(private val kok: LinearLayout) : RecyclerView.ViewHolder(kok) {
            private val thumbView: ImageView
            private val baslikView: TextView
            private val avatarView: ImageView
            private val kanalView: TextView

            init {
                val context = kok.context
                val density = context.resources.displayMetrics.density
                val thumbW = (168 * density).toInt()
                val thumbH = (94 * density).toInt()

                val thumbKutu = FrameLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(thumbW, thumbH)
                }
                thumbView = ImageView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val canliRozet = TextView(context).apply {
                    text = context.getString(R.string.youtube_live_badge)
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    background = ContextCompat.getDrawable(context, R.drawable.bg_guide_live_badge)
                    val px = (6 * density).toInt()
                    val py = (2 * density).toInt()
                    setPadding(px, py, px, py)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START,
                    ).apply {
                        val m = (6 * density).toInt()
                        setMargins(m, m, m, m)
                    }
                }
                thumbKutu.addView(thumbView)
                thumbKutu.addView(canliRozet)

                val sagKutu = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (14 * density).toInt()
                    }
                }
                baslikView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }

                val kanalSatir = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (6 * density).toInt() }
                }
                val miniAvatarSize = (20 * density).toInt()
                avatarView = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(miniAvatarSize, miniAvatarSize).apply {
                        marginEnd = (6 * density).toInt()
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                kanalView = TextView(context).apply {
                    setTextColor(ContextCompat.getColor(context, R.color.accent))
                    textSize = 13f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                kanalSatir.addView(avatarView)
                kanalSatir.addView(kanalView)

                val aksiyonIpucu = TextView(context).apply {
                    text = context.getString(R.string.youtube_live_row_action_hint)
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 11f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (6 * density).toInt() }
                }

                sagKutu.addView(baslikView)
                sagKutu.addView(kanalSatir)
                sagKutu.addView(aksiyonIpucu)

                kok.addView(thumbKutu)
                kok.addView(sagKutu)
            }

            fun bagla(
                yayin: YoutubeCanliYayin,
                logoUrl: String,
                onTamEkran: (YoutubeCanliYayin) -> Unit,
                onPip: (YoutubeCanliYayin) -> Unit,
                onOdak: () -> Unit,
            ) {
                val radius = 10f * kok.resources.displayMetrics.density
                thumbView.load(yayin.kucukResimUrl) {
                    crossfade(true)
                    transformations(RoundedCornersTransformation(radius))
                    placeholder(R.drawable.ic_tv)
                    error(R.drawable.ic_tv)
                }
                avatarView.load(logoUrl.ifBlank { null }) {
                    crossfade(true)
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.ic_live)
                    error(R.drawable.ic_live)
                }
                baslikView.text = yayin.yayinBasligi
                kanalView.text = yayin.kanalAdi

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
                kok.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) onOdak()
                }
            }
        }
    }
}
