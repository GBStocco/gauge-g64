# Gauge Wi-Fi OTA: manter as classes do app (Activity, aliases de ícone e
# callbacks) e deixar o R8 remover o resto, principalmente os ícones não
# usados do material-icons-extended.
-keep class br.com.gauge.wifi.** { *; }
-keepattributes Signature, InnerClasses, EnclosingMethod
-dontwarn io.github.itshedimisawi.vitro.**
