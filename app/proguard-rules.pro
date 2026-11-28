# TVApp proguard rules.
# Not: IJK/ijkplayer kodu ve keep kurallari tamamen kaldirildi (OPT-1.6).

# Media3 DefaultRenderersFactory reflection ile FFmpeg ses cozucusunu yukler.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class org.jellyfin.media3.** { *; }
