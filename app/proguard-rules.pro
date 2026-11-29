# DualDex R8 / ProGuard rules.
#
# Release minification is OFF by default (see app/build.gradle.kts); enable a
# dry run with -Pdualdex.enableMinify=true. These rules keep everything the
# native library (libdualdex_native.so) resolves by name at runtime.
# tools/ci/check_proguard_jni_rules.py verifies every JNI-referenced class in
# app/src/main/cpp and native/src is covered here.

# --- JNI-bound classes: native methods are looked up as Java_com_dualdex_* ---
# The classes, and their `native` (Kotlin `external`) members, must keep names.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.dualdex.emulator.LibretroHost { *; }
-keep class com.dualdex.pokemon.PokemonBridge { *; }
-keep class com.dualdex.calculator.DamageCalculator { *; }

# --- Classes instantiated from C via FindClass + GetMethodID("<init>", sig) ---
# dualdex_jni.c: PARSED_POKEMON_SIG / PLAYER_LOCATION_SIG constructors, and
# NewObjectArray element classes.
-keep class com.dualdex.pokemon.ParsedPokemon {
    <init>(...);
}
-keep class com.dualdex.pokemon.PlayerLocation {
    <init>(...);
}

# Keep generic signatures/annotations used by reflection-adjacent code.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod

# No Gson/WebView JavascriptInterface/reflective View entry points exist in
# app sources (JSON uses org.json). Android-framework inflated views are covered
# by the AAPT-generated rules.
