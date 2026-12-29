# Yuyan IME consumer keep rules (trimmed from imesdk/proguard.cfg: the
# upstream file's blanket keeps and -repackageclasses must not leak into
# the host app; only the name-sensitive parts are kept here).

# JNI static registration: symbol names derive from the class FQN.
-keep class com.yuyan.inputmethod.core.Rime { *; }
-keep class com.yuyan.inputmethod.core.Rime$Companion { *; }
-keep class com.yuyan.inputmethod.core.SchemaItem { *; }
-keep class com.yuyan.inputmethod.core.CandidateListItem { *; }
-keep class com.yuyan.inputmethod.core.RimeComposition { *; }
-keep class com.yuyan.inputmethod.core.RimeMenu { *; }
-keep class com.yuyan.inputmethod.core.RimeCommit { *; }
-keep class com.yuyan.inputmethod.core.RimeContext { *; }
-keep class com.yuyan.inputmethod.core.RimeStatus { *; }
-keep class com.yuyan.inputmethod.core.RimeNotification { *; }
-keep class com.yuyan.inputmethod.core.RimeNotification$** { *; }

# Navigation graph instantiates fragments by class-name string.
-keep class com.yuyan.imemodule.ui.fragment.** { *; }
-keep class com.yuyan.imemodule.ui.setup.** { *; }
-keep class * extends androidx.fragment.app.Fragment { <init>(); }

# IME service and other components are instantiated by the system.
-keep class * extends android.inputmethodservice.AbstractInputMethodService { *; }
-keep public class * extends android.app.Service { *; }
-keep public class * extends android.content.ContentProvider { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepnames class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepattributes *Annotation*,Signature,InnerClasses
-dontwarn com.yuyan.**
