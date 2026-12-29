package com.tvapp.livetv.web

import java.net.URI

/**
 * YouTube video linklerinden veya dogrudan ID'lerden 11 karakterlik video kimligini cozer.
 */
object YoutubeAdresCozumleyici {
    private val VIDEO_ID_DESENI = Regex("^[A-Za-z0-9_-]{11}$")

    fun videoIdCoz(girdi: String): String? {
        val temiz = girdi.trim()
        if (temiz.isEmpty()) return null
        if (VIDEO_ID_DESENI.matches(temiz)) return temiz

        val uri = runCatching { URI(temiz) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return null

        val parcalar = uri.path?.split('/')?.filter { it.isNotBlank() }.orEmpty()
        val aday = when {
            host == "youtu.be" || host.endsWith(".youtu.be") -> parcalar.firstOrNull()
            host.contains("youtube.com") || host.contains("youtube-nocookie.com") -> {
                val queryV = sorguParametresi(uri.rawQuery, "v")
                when {
                    !queryV.isNullOrBlank() -> queryV
                    parcalar.size >= 2 && parcalar[0] in listOf("shorts", "live", "embed", "v") -> parcalar[1]
                    else -> null
                }
            }
            else -> null
        }?.trim()

        return aday?.takeIf { VIDEO_ID_DESENI.matches(it) }
    }

    fun embedUrlUret(videoId: String, sessizBasla: Boolean = true): String {
        val muteDegeri = if (sessizBasla) 1 else 0
        return "https://www.youtube.com/embed/$videoId?autoplay=1&mute=$muteDegeri&controls=0&playsinline=1&rel=0&modestbranding=1&enablejsapi=1"
    }

    fun embedOriginUret(packageName: String): String =
        "https://${packageName.trim().ifBlank { "com.tvapp.livetv" }}"

    fun embedHtmlUret(videoId: String, sessizBasla: Boolean = true): String {
        val url = embedUrlUret(videoId, sessizBasla)
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width,initial-scale=1.0">
              <style>html,body,iframe{margin:0;padding:0;width:100%;height:100%;background:#000;border:0;overflow:hidden}</style>
            </head>
            <body>
              <iframe
                id="ytplayer"
                src="$url"
                referrerpolicy="strict-origin-when-cross-origin"
                allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; fullscreen"
                allowfullscreen>
              </iframe>
              <script>
                window.__ytPaused = false;
                window.__ytTime = 0;
                window.__ytDuration = 0;
                function ytCmd(func, args) {
                  var f = document.getElementById('ytplayer');
                  if (!f || !f.contentWindow) return;
                  f.contentWindow.postMessage(JSON.stringify({
                    event: 'command',
                    func: func,
                    args: args || []
                  }), '*');
                }
                window.addEventListener('message', function(ev) {
                  try {
                    var msg = typeof ev.data === 'string' ? JSON.parse(ev.data) : ev.data;
                    if (!msg || !msg.info) return;
                    if (typeof msg.info.currentTime === 'number') window.__ytTime = msg.info.currentTime;
                    if (typeof msg.info.duration === 'number') window.__ytDuration = msg.info.duration;
                    if (typeof msg.info.playerState === 'number') {
                      if (msg.info.playerState === 2) window.__ytPaused = true;
                      else if (msg.info.playerState === 1) window.__ytPaused = false;
                    }
                    if (window.AndroidYtBridge && window.AndroidYtBridge.onState) {
                      window.AndroidYtBridge.onState(window.__ytTime || 0, window.__ytDuration || 0, !!window.__ytPaused);
                    }
                  } catch(e) {}
                });
                (function(){
                  var f = document.getElementById('ytplayer');
                  if (f) f.addEventListener('load', function() {
                    if (f.contentWindow) {
                      f.contentWindow.postMessage(JSON.stringify({ event: 'listening', id: 1 }), '*');
                    }
                  });
                })();
                window.setYtMuted = function(muted) {
                  ytCmd(muted ? 'mute' : 'unMute', []);
                };
                window.ytTogglePlay = function() {
                  if (window.__ytPaused) {
                    ytCmd('playVideo', []);
                    window.__ytPaused = false;
                  } else {
                    ytCmd('pauseVideo', []);
                    window.__ytPaused = true;
                  }
                };
                window.ytSeekBy = function(delta) {
                  var hedef = Math.max(0, (window.__ytTime || 0) + delta);
                  window.__ytTime = hedef;
                  ytCmd('seekTo', [hedef, true]);
                };
                window.ytJumpLive = function() {
                  var hedef = (window.__ytDuration && window.__ytDuration > 0) ? window.__ytDuration : 999999;
                  window.__ytTime = hedef;
                  ytCmd('seekTo', [hedef, true]);
                  ytCmd('playVideo', []);
                  window.__ytPaused = false;
                };
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun sorguParametresi(rawQuery: String?, anahtar: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&')
            .asSequence()
            .map { it.split('=', limit = 2) }
            .firstOrNull { it.firstOrNull() == anahtar }
            ?.getOrNull(1)
    }
}
