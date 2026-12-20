# JNI entry points in ncnn_jni.cpp are resolved by exact class + method
# name (Java_org_autojs_feature_ncnn_NcnnNative_*), so the declaring class
# and its native methods must survive shrinking/obfuscation in the host app
# and in packaged single-APK apps.
-keep class org.autojs.feature.ncnn.NcnnNative {
    native <methods>;
}
-keep class org.autojs.feature.ncnn.NcnnRuntime { *; }
-keep class org.autojs.feature.ncnn.NativeNcnnRuntime { *; }
-keep class org.autojs.feature.ncnn.NcnnOptions { *; }
-keep class org.autojs.feature.ncnn.NcnnTensor { *; }
-keep enum org.autojs.feature.ncnn.NcnnBackend { *; }
-keep enum org.autojs.feature.ncnn.CpuBinding { *; }
