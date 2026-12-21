# Lab 1.0.4 audit: minify is OFF for debug/release today, but keep
# rules ready so enabling R8 later cannot strip reflection-heavy
# extraction code (NewPipeExtractor, Rhino cipher JS, models).
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class com.flute.engine.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
