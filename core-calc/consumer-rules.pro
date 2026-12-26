# Applied by every app that consumes :core-calc. calc_jni.c binds these native
# methods by name; tools/ci/check_proguard_jni_rules.py verifies the coverage.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.dualdex.core.calc.QuickJsCalcBridge { *; }
