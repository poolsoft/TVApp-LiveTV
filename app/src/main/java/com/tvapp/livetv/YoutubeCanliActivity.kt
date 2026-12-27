package com.tvapp.livetv

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
import com.tvapp.livetv.databinding.ActivityYoutubeLiveBinding
import com.tvapp.livetv.web.WebAdminHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Takip edilen YouTube kanallarindaki aktif canli yayinlari kumanda dostu listede gosterir.
 */
class YoutubeCanliActivity : AppCompatActivity() {

    private lateinit var binding: ActivityYoutubeLiveBinding
    private lateinit var store: YoutubeAbonelikStore
    private lateinit var adapter: CanliYayinAdapter
    private var taramaJob: Job? = null
    private var oauthPollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeLiveBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = YoutubeAbonelikStore(this)

        adapter = CanliYayinAdapter(
            onTamEkran = { yayin -> yayiniAc(yayin, tamEkran = true) },
            onPip = { yayin -> yayiniAc(yayin, tamEkran = false) },
        )
        binding.ytLiveRecycler.layoutManager = LinearLayoutManager(this)
        binding.ytLiveRecycler.adapter = adapter

        binding.ytCloseButton.setOnClickListener { finish() }
        binding.ytRefreshButton.setOnClickListener { canlilariTara() }
        binding.ytGoogleButton.setOnClickListener { googleMenusuAc() }

        canlilariTara()
    }

    override fun onDestroy() {
        taramaJob?.cancel()
        oauthPollJob?.cancel()
        super.onDestroy()
    }

    private fun yayiniAc(yayin: YoutubeCanliYayin, tamEkran: Boolean) {
        val iletildi = WebAdminHost.youtubePipIstegiGonder(yayin.videoId, tamEkran = tamEkran)
        if (!iletildi) {
            Toast.makeText(this, R.string.youtube_live_player_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        finish()
    }

    private fun canlilariTara() {
        taramaJob?.cancel()
        val kanallar = store.kanallariOku()
        binding.ytLiveSubtitle.text = getString(R.string.youtube_live_scanning, kanallar.size)
        if (kanallar.isEmpty()) {
            adapter.submitList(emptyList())
            binding.ytLoadingBar.visibility = View.GONE
            binding.ytEmptyText.visibility = View.VISIBLE
            binding.ytEmptyText.text = getString(R.string.youtube_live_empty_channels)
            binding.ytGoogleButton.requestFocus()
            return
        }

        binding.ytLoadingBar.visibility = View.VISIBLE
        binding.ytEmptyText.visibility = View.GONE
        taramaJob = lifecycleScope.launch {
            val canlilar = withContext(Dispatchers.IO) {
                YoutubeCanliTarayici.topluCanliTara(kanallar)
            }
            if (isFinishing || isDestroyed) return@launch
            binding.ytLoadingBar.visibility = View.GONE
            binding.ytLiveSubtitle.text = getString(
                R.string.youtube_live_subtitle,
                kanallar.size,
                canlilar.size,
            )
            adapter.submitList(canlilar)
            if (canlilar.isEmpty()) {
                binding.ytEmptyText.visibility = View.VISIBLE
                binding.ytEmptyText.text = getString(R.string.youtube_live_none_active, kanallar.size)
                binding.ytRefreshButton.requestFocus()
            } else {
                binding.ytEmptyText.visibility = View.GONE
                binding.ytLiveRecycler.post {
                    binding.ytLiveRecycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun googleMenusuAc() {
        if (store.oauthBagliMi()) {
            val secenekler = arrayOf(
                getString(R.string.youtube_live_oauth_sync_now),
                getString(R.string.youtube_live_oauth_disconnect),
            )
            AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.youtube_live_google_btn)
                .setItems(secenekler) { _, secim ->
                    when (secim) {
                        0 -> abonelikleriEsitle()
                        1 -> {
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
            AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.youtube_live_google_btn)
                .setMessage(R.string.youtube_live_oauth_need_client_id)
                .setPositiveButton(R.string.close, null)
                .show()
            return
        }

        cihazGirisiBaslat()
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
            val oge = ogeler[position]
            holder.bagla(oge, onTamEkran, onPip)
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
}
