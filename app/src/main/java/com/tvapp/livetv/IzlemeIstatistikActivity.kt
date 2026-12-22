package com.tvapp.livetv

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.tvapp.livetv.data.IzlemeIstatistikStore
import com.tvapp.livetv.databinding.ActivityWatchStatsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class IzlemeIstatistikActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWatchStatsBinding
    private lateinit var store: IzlemeIstatistikStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWatchStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = IzlemeIstatistikStore(this)

        binding.statsCloseButton.setOnClickListener { finish() }
        binding.statsClearButton.setOnClickListener {
            AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.watch_stats_clear)
                .setMessage(R.string.watch_stats_clear_confirm)
                .setPositiveButton(R.string.delete) { _, _ ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { store.temizle() }
                        verileriYukle()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        verileriYukle()
    }

    private fun verileriYukle() {
        lifecycleScope.launch {
            val ozet = withContext(Dispatchers.IO) { store.ozetOlustur() }
            if (isFinishing || isDestroyed) return@launch

            binding.statsTotalValue.text = IzlemeIstatistikStore.sureBicimle(ozet.toplamSaniye)
            binding.statsTodayValue.text = IzlemeIstatistikStore.sureBicimle(ozet.bugunSaniye)
            binding.statsWeekValue.text = IzlemeIstatistikStore.sureBicimle(ozet.son7GunSaniye)
            binding.statsSourcesValue.text = getString(
                R.string.watch_stats_sources_format,
                IzlemeIstatistikStore.sureBicimle(ozet.uyduSaniye),
                IzlemeIstatistikStore.sureBicimle(ozet.iptvSaniye),
            )

            val bos = ozet.enCokIzlenenKanallar.isEmpty()
            binding.statsEmptyText.visibility = if (bos) View.VISIBLE else View.GONE
            binding.statsListsRow.visibility = if (bos) View.GONE else View.VISIBLE

            binding.statsChannelsContainer.removeAllViews()
            val maxKanalSaniye = ozet.enCokIzlenenKanallar.maxOfOrNull { it.toplamSaniye }?.coerceAtLeast(1L) ?: 1L
            ozet.enCokIzlenenKanallar.forEachIndexed { index, kayit ->
                val kaynakEtiketi = if (kayit.kaynakTuru == "IPTV") "IPTV" else "DVB"
                satirEkle(
                    container = binding.statsChannelsContainer,
                    baslik = "${index + 1}. ${kayit.kanalAdi} (${kayit.izlenmeSayisi}× · $kaynakEtiketi)",
                    sure = IzlemeIstatistikStore.sureBicimle(kayit.toplamSaniye),
                    yuzde = ((kayit.toplamSaniye * 100L) / maxKanalSaniye).toInt().coerceIn(2, 100),
                )
            }

            binding.statsCategoriesContainer.removeAllViews()
            val maxKatSaniye = ozet.enCokIzlenenKategoriler.maxOfOrNull { it.toplamSaniye }?.coerceAtLeast(1L) ?: 1L
            ozet.enCokIzlenenKategoriler.forEach { kat ->
                satirEkle(
                    container = binding.statsCategoriesContainer,
                    baslik = kat.kategori,
                    sure = IzlemeIstatistikStore.sureBicimle(kat.toplamSaniye),
                    yuzde = ((kat.toplamSaniye * 100L) / maxKatSaniye).toInt().coerceIn(2, 100),
                )
            }
            binding.statsCloseButton.requestFocus()
        }
    }

    private fun satirEkle(
        container: LinearLayout,
        baslik: String,
        sure: String,
        yuzde: Int,
    ) {
        val satir = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (resources.displayMetrics.density * 6).toInt()
            setPadding(0, pad, 0, pad)
        }
        val ust = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val adView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = baslik
            setTextColor(ContextCompat.getColor(this@IzlemeIstatistikActivity, R.color.text_primary))
            textSize = 14f
            maxLines = 1
        }
        val sureView = TextView(this).apply {
            text = sure
            setTextColor(ContextCompat.getColor(this@IzlemeIstatistikActivity, R.color.accent))
            textSize = 13f
        }
        ust.addView(adView)
        ust.addView(sureView)

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.density * 5).toInt(),
            ).apply {
                topMargin = (resources.displayMetrics.density * 4).toInt()
            }
            max = 100
            progress = yuzde
            progressTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this@IzlemeIstatistikActivity, R.color.accent),
            )
            progressBackgroundTintList = ColorStateList.valueOf(0xFF2B3842.toInt())
        }
        satir.addView(ust)
        satir.addView(bar)
        container.addView(satir)
    }
}
