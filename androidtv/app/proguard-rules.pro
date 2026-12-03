# CloudStream plugins are loaded at run time and call into these libraries by name,
# so R8 must neither remove nor rename anything in them.
-keep class com.lagradost.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
-keep class org.jsoup.** { *; }
-keep class com.fleeksoft.** { *; }
-keep class com.fasterxml.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class org.mozilla.** { *; }
-keep class io.ktor.** { *; }
-keep class dev.whyoleg.** { *; }
-keep class org.schabi.** { *; }
-keep class com.grack.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,RuntimeVisible*Annotations,Exceptions,SourceFile,LineNumberTable
-dontwarn **
# Aniyomi extensions are loaded at run time and use these by name too.
-keep class eu.kanade.** { *; }
-keep class tachiyomi.** { *; }
-keep class mihon.** { *; }
-keep class uy.kohesive.** { *; }
-keep class rx.** { *; }
-keep class fi.iki.elonen.** { *; }
-keep class app.cash.quickjs.** { *; }
-keep class androidx.preference.** { *; }
# Injekt reads the type of each registration from an anonymous subclass's generic
# signature; R8 strips that unless those subclasses are kept.
-keep class * extends uy.kohesive.injekt.api.FullTypeReference { *; }
-keep class * extends uy.kohesive.injekt.api.TypeReference { *; }
-keep class app.kumo.tv.Aniyomi** { *; }
-keep class dev.mihon.** { *; }
