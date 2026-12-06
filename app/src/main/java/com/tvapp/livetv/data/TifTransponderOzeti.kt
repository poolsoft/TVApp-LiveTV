package com.tvapp.livetv.data

/**
 * TifRepository.channelRawValues ciktisindan gercek DVB-S2 / TIF transponder
 * kimlik ve yayin alanlarini suzer; olmayan alanlari uydurmaz.
 */
object TifTransponderOzeti {
    fun transponderOzetSatirlari(rawValues: List<Pair<String, String>>): List<Pair<String, String>> {
        if (rawValues.isEmpty()) return emptyList()
        val harita = rawValues.associate { it.first to it.second.trim() }

        fun temizDeger(anahtar: String): String? =
            harita[anahtar]?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

        val sonuc = mutableListOf<Pair<String, String>>()

        val onid = temizDeger("original_network_id")?.toIntOrNull() ?: 0
        val tsid = temizDeger("transport_stream_id")?.toIntOrNull() ?: 0
        val sid = temizDeger("service_id")?.toIntOrNull() ?: 0
        if (onid > 0 || tsid > 0 || sid > 0) {
            sonuc += "ONID / TSID / SID" to "$onid / $tsid / $sid"
        }

        temizDeger("internal_provider_data.frequency")?.let { sonuc += "Frekans" to it }
        temizDeger("internal_provider_data.symbolRate")?.let { sonuc += "Sembol Oranı" to it }
        temizDeger("internal_provider_data.polarization")?.let { sonuc += "Polarizasyon" to it }
        temizDeger("internal_provider_data.satelliteId")?.let { sonuc += "Uydu" to it }
        temizDeger("internal_provider_data.transponderId")?.let { sonuc += "Transponder" to it }

        return sonuc
    }
}
