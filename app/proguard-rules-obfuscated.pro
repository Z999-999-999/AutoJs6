# R8 keep rules for the obfuscated inrt packaging template ONLY
# (buildType releaseObfuscated; the host app is never minified).
#
# Strategy: class names are obfuscated except where a name is a contract
# (manifest/AAPT2, JNI Java_ symbols, Room db-schemas asset paths,
# AIDL parcelables, builder manifest matching, com.stardust aliases).
# Public member names are kept everywhere: Rhino exposes Java objects to
# scripts by reflection, so the public API surface is the product API.
# Private/internal members shrink and rename freely.
#
# Maintenance: when adding a script-visible class, a native method, a
# Room database, an AIDL parcelable, a manifest component the builder
# matches by name, or a com.stardust alias target, extend this file in
# the same change and re-run the obfuscated-template device matrix.
# See docs/ocr-yolo-hid/PACKAGING.md section 11.

# ---- attributes: Gson/FuzzyDeserializer/Room/kotlin-reflect reflection ----
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions,SourceFile,LineNumberTable
-keep class kotlin.Metadata { *; }

-dontwarn org.mozilla.javascript.**
-dontwarn com.makeramen.**
-dontwarn org.junit.**
-dontwarn junit.**
-dontwarn jackpal.androidterm.**
-dontwarn com.iwebpp.nodeandroid.**
-dontwarn com.pushtorefresh.storio.**
-dontwarn java.lang.invoke.*
-dontwarn **$$Lambda$*
# Optional deps not packaged in inrt (R8 missing-class, CI 51318062999)
-dontwarn org.joda.convert.**
-dontwarn org.slf4j.impl.**

# Rhino engine: scripts and host code reflect over it by name.
-keep class org.mozilla.javascript.** { *; }

# ---- script reflection surface ----
# Every public constructor/field/method keeps its name and stays alive
# (Rhino javaToJS, UiSelector/NodeMethodRegistry name tables, bean
# properties, GlobalJavaClasses). Class names still obfuscate.
-keepclassmembers class ** {
    public <init>(...);
    public <fields>;
    public <methods>;
}

# NodeMethodRegistry classifies UiObject methods by the org.autojs.
# package prefix; renaming the class would drop its own methods.
-keep class org.autojs.autojs.core.automator.UiObject { *; }
-keep class org.autojs.autojs.core.automator.UiObject$* { *; }

# OCR/YOLO script instances are called through Rhino reflection.
-keep class org.autojs.autojs.runtime.api.modules.feature.OcrScriptInstance { *; }
-keep class org.autojs.autojs.runtime.api.modules.feature.YoloScriptInstance { *; }

# WebView JS bridges are called by name from page JS.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# EventBus
-keep class org.greenrobot.eventbus.** { *; }
-keepclassmembers class ** {
    @org.greenrobot.eventbus.Subscribe <methods>;
}
-keep enum org.greenrobot.eventbus.ThreadMode { *; }

# Gson JSONObject subclasses keep fields.
-keep class * extends org.json.JSONObject {
    <fields>;
}

# ---- JNI: Java_ export symbols resolve by class + method name ----
-keepclasseswithmembernames class * {
    native <methods>;
}
# Plugin-provided .so files bind to these host classes by name.
-keep class org.autojs.autojs.runtime.api.PngQuantBridge { *; }
-keep class org.autojs.autojs.runtime.api.PngQuantBridge$* { *; }
-keep class org.opencv.** { *; }
-keep class com.baidu.paddle.lite.ocr.** { *; }
-keep class jackpal.androidterm.** { *; }
# feature-ncnn (NcnnNative etc.) is covered by its consumer-rules.

# ---- Room: class name is the db-schemas/<fqcn>/ asset path ----
-keep class org.autojs.autojs.storage.history.HistoryDatabase { *; }
-keep class org.autojs.autojs.storage.history.HistoryDatabase_Impl { <init>(); }
-keep class org.autojs.autojs.theme.app.ColorHistoryDatabase { *; }
-keep class org.autojs.autojs.theme.app.ColorHistoryDatabase_Impl { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { <init>(); }

# ---- Gson models: field names / annotations / reflective methods ----
-keepclassmembers class ** {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class org.autojs.autojs.project.** { *; }
-keep class org.autojs.autojs.core.accessibility.LayoutSnapshotFiles$LayoutSnapshot { <fields>; }
-keep class org.autojs.autojs.core.accessibility.NodeInfoSnapshot { <fields>; }
-keep class org.autojs.autojs.core.accessibility.inspector.FilterProfileCatalog$ProfileJson { <fields>; }
-keep class org.autojs.autojs.core.accessibility.inspector.FilterProfileCatalog$RangeJson { <fields>; }
-keep class org.autojs.autojs.core.accessibility.inspector.QueryHistory$Entry { <fields>; }

# ---- Parcelable / persisted class names ----
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepnames class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepnames class org.autojs.autojs.execution.ExecutionConfig
# WorkManager stores Worker class names in its database across upgrades.
-keepnames class * extends androidx.work.ListenableWorker
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}
# Shizuku user service is referenced by class name only.
-keep class org.autojs.autojs.core.shizuku.UserService { <init>(...); }
-keepnames class org.autojs.autojs.core.shizuku.IUserService
-keepnames class org.autojs.autojs.core.shizuku.IRemoteShellProcess
# Launched by app_process; class and entry-point names are fixed.
-keep class org.autojs.autojs.core.accessibility.control.RestrictedSettingsEcmProbe {
    public static void main(java.lang.String[]);
}

# ---- plugin contract: AIDL parcelables unparcel by class name ----
-keep class org.autojs.plugin.common.api.PluginInfo { *; }
-keep class org.autojs.plugin.paddle.ocr.api.** { *; }
-keep class org.autojs.plugin.mlkit.barcode.api.** { *; }
-keepnames class org.autojs.plugin.ai.provider.api.**
-keepnames class org.autojs.plugin.bun.runtime.api.**
-keepnames class org.autojs.plugin.python.runtime.api.**
# Other plugin-api modules ship their own consumer-rules keeps.

# ---- builder manifest matching by component class name ----
# The packaging builder deletes/renames these components in the binary
# manifest by exact name (feature pruning, IME label, Node service
# probe), so they must not be renamed. AAPT2 already keeps manifest
# components; these lines make the contract explicit and cover the
# variant-injected HID receiver.
-keep class org.autojs.autojs.runtime.api.modules.feature.HidConnectionActivity { *; }
-keep class org.autojs.autojs.runtime.api.modules.feature.HidAccessoryReceiver { *; }
-keep class org.autojs.autojs.external.open.EditIntentActivity { *; }
-keep class org.autojs.autojs.external.open.RunIntentActivity { *; }
-keep class org.autojs.autojs.external.open.ImportIntentActivity { *; }
-keep class org.autojs.autojs.external.tile.LayoutBoundsTile { *; }
-keep class org.autojs.autojs.external.tile.LayoutHierarchyTile { *; }
# Also matched as a string in ImeController.SERVICE_CLASS.
-keep class org.autojs.feature.ime.AutoJsImeService { *; }
-keep class org.autojs.autojs.engine.NativeNodeEmbeddedScriptService { *; }

# Preference XML custom classes (AAPT2 coverage uncertain).
-keep class org.autojs.autojs.inrt.theme.preference.* { <init>(...); }
-keep class org.autojs.autojs.theme.preference.* { <init>(...); }

# ---- common Android keeps ----
-keepclassmembers public class * extends android.view.View {
   void set*(***);
   *** get*();
}
-keepclassmembers class * extends android.app.Activity {
   public void *(android.view.View);
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class **.R$* {
    public static <fields>;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
-keepclasseswithmembers class * {
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
}
-keep class * extends java.util.ListResourceBundle {
    protected java.lang.Object[][] getContents();
}
-keep public class com.google.android.gms.common.internal.safeparcel.SafeParcelable {
    public static final *** NULL;
}
-keepnames @com.google.android.gms.common.annotation.KeepName class *
-keepclassmembernames class * {
    @com.google.android.gms.common.annotation.KeepName *;
}
-keep class com.hjq.toast.** { *; }

# ---- com.stardust alias targets ----
# StardustClassAliases maps com.stardust.* script names to these host
# class-name strings, resolved via loadClass at runtime. Renaming any
# target (or its nested classes) breaks the alias. Generated from
# StardustClassAliases.kt; regenerate when the table changes.

-keep class org.autojs.autojs.AutoJs { public <init>(...); public *; }
-keep class org.autojs.autojs.AutoJs$* { public <init>(...); public *; }
-keep class org.autojs.autojs.annotation.ScriptClass { public <init>(...); public *; }
-keep class org.autojs.autojs.annotation.ScriptClass$* { public <init>(...); public *; }
-keep class org.autojs.autojs.annotation.ScriptInterface { public <init>(...); public *; }
-keep class org.autojs.autojs.annotation.ScriptInterface$* { public <init>(...); public *; }
-keep class org.autojs.autojs.annotation.ScriptVariable { public <init>(...); public *; }
-keep class org.autojs.autojs.annotation.ScriptVariable$* { public <init>(...); public *; }
-keep class org.autojs.autojs.app.Fragment { public <init>(...); public *; }
-keep class org.autojs.autojs.app.Fragment$* { public <init>(...); public *; }
-keep class org.autojs.autojs.app.FragmentPagerAdapterBuilder { public <init>(...); public *; }
-keep class org.autojs.autojs.app.FragmentPagerAdapterBuilder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.app.GlobalAppContext { public <init>(...); public *; }
-keep class org.autojs.autojs.app.GlobalAppContext$* { public <init>(...); public *; }
-keep class org.autojs.autojs.app.OnActivityResultDelegate { public <init>(...); public *; }
-keep class org.autojs.autojs.app.OnActivityResultDelegate$* { public <init>(...); public *; }
-keep class org.autojs.autojs.app.SimpleActivityLifecycleCallbacks { public <init>(...); public *; }
-keep class org.autojs.autojs.app.SimpleActivityLifecycleCallbacks$* { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.ConcurrentArrayList { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.ConcurrentArrayList$* { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.UnderUseExecutors { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.UnderUseExecutors$* { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.Value { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.Value$* { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.VolatileBox { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.VolatileBox$* { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.VolatileDispose { public <init>(...); public *; }
-keep class org.autojs.autojs.concurrent.VolatileDispose$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityBridge { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityBridge$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityNodeInfoAllocator { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityNodeInfoAllocator$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityNodeInfoHelper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityNodeInfoHelper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityNotificationObserver { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityNotificationObserver$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityService { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityService$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityServiceUsher { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.AccessibilityServiceUsher$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.KeyInterceptor { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.KeyInterceptor$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.LayoutInspector { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.LayoutInspector$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.NodeInfo { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.NodeInfo$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.NotificationListener { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.NotificationListener$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.OnKeyListener { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.OnKeyListener$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.SimpleActionAutomator { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.SimpleActionAutomator$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.UiSelector { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.UiSelector$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.event.AccessibilityDelegate { public <init>(...); public *; }
-keep class org.autojs.autojs.core.accessibility.event.AccessibilityDelegate$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.activity.ActivityInfoProvider { public <init>(...); public *; }
-keep class org.autojs.autojs.core.activity.ActivityInfoProvider$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.ActionArgument { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.ActionArgument$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.GlobalActionAutomator { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.GlobalActionAutomator$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.UiObject { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.UiObject$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.UiObjectCollection { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.UiObjectCollection$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.Able { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.Able$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ActionFactory { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ActionFactory$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ActionTarget { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ActionTarget$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.DepthFirstSearchTargetAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.DepthFirstSearchTargetAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.FilterAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.FilterAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ScrollAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ScrollAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ScrollMaxAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.ScrollMaxAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.SearchTargetAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.SearchTargetAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.SearchUpTargetAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.SearchUpTargetAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.SimpleAction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.action.SimpleAction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.BooleanFilter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.BooleanFilter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.BoundsFilter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.BoundsFilter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.Filter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.Filter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.IdFilter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.IdFilter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.IntFilter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.filter.IntFilter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.search.BFS { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.search.BFS$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.search.DFS { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.search.DFS$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.search.SearchAlgorithm { public <init>(...); public *; }
-keep class org.autojs.autojs.core.automator.search.SearchAlgorithm$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.broadcast.Broadcast { public <init>(...); public *; }
-keep class org.autojs.autojs.core.broadcast.Broadcast$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.broadcast.BroadcastEmitter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.broadcast.BroadcastEmitter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.ConsoleFloaty { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.ConsoleFloaty$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.ConsoleImpl { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.ConsoleImpl$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.ConsoleView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.ConsoleView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.GlobalConsole { public <init>(...); public *; }
-keep class org.autojs.autojs.core.console.GlobalConsole$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.CursorHelper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.CursorHelper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.Database { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.Database$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.DatabaseResultSet { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.DatabaseResultSet$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.DatabaseVoidCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.DatabaseVoidCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.StatementCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.StatementCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.StatementErrorCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.StatementErrorCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.Transaction { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.Transaction$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.TransactionCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.TransactionCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.TransactionErrorCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.core.database.TransactionErrorCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.eventloop.EventEmitter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.eventloop.EventEmitter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.eventloop.SimpleEvent { public <init>(...); public *; }
-keep class org.autojs.autojs.core.eventloop.SimpleEvent$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.floaty.BaseResizableFloatyWindow { public <init>(...); public *; }
-keep class org.autojs.autojs.core.floaty.BaseResizableFloatyWindow$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.floaty.RawWindow { public <init>(...); public *; }
-keep class org.autojs.autojs.core.floaty.RawWindow$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.graphics.ScriptCanvas { public <init>(...); public *; }
-keep class org.autojs.autojs.core.graphics.ScriptCanvas$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.http.MutableOkHttp { public <init>(...); public *; }
-keep class org.autojs.autojs.core.http.MutableOkHttp$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.ColorDetector { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.ColorDetector$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.ColorFinder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.ColorFinder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.Colors { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.Colors$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.ImageWrapper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.ImageWrapper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.TemplateMatching { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.TemplateMatching$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.capture.ScreenCaptureRequester { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.capture.ScreenCaptureRequester$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.capture.ScreenCapturer { public <init>(...); public *; }
-keep class org.autojs.autojs.core.image.capture.ScreenCapturer$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.InputDevices { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.InputDevices$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.InputEventCodes { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.InputEventCodes$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.InputEventObserver { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.InputEventObserver$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.KeyEventDispatcher { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.KeyEventDispatcher$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.RootAutomator { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.RootAutomator$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.ShellKeyObserver { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.ShellKeyObserver$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.TouchObserver { public <init>(...); public *; }
-keep class org.autojs.autojs.core.inputevent.TouchObserver$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.internal.Functions { public <init>(...); public *; }
-keep class org.autojs.autojs.core.internal.Functions$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.LooperHelper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.LooperHelper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.Loopers { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.Loopers$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.MainThreadProxy { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.MainThreadProxy$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.Timer { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.Timer$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.TimerThread { public <init>(...); public *; }
-keep class org.autojs.autojs.core.looper.TimerThread$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.notification.Notification { public <init>(...); public *; }
-keep class org.autojs.autojs.core.notification.Notification$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.notification.NotificationListenerService { public <init>(...); public *; }
-keep class org.autojs.autojs.core.notification.NotificationListenerService$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.opencv.Mat { public <init>(...); public *; }
-keep class org.autojs.autojs.core.opencv.Mat$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.opencv.MatOfPoint { public <init>(...); public *; }
-keep class org.autojs.autojs.core.opencv.MatOfPoint$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.opencv.OpenCVHelper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.opencv.OpenCVHelper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.OnRequestPermissionsResultCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.OnRequestPermissionsResultCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.PermissionRequestActivity { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.PermissionRequestActivity$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.PermissionRequestProxyActivity { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.PermissionRequestProxyActivity$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.Permissions { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.Permissions$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.RequestPermissionCallbacks { public <init>(...); public *; }
-keep class org.autojs.autojs.core.permission.RequestPermissionCallbacks$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.plugin.Plugin { public <init>(...); public *; }
-keep class org.autojs.autojs.core.plugin.Plugin$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.pref.Pref { public <init>(...); public *; }
-keep class org.autojs.autojs.core.pref.Pref$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.Recorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.Recorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.accessibility.AccessibilityActionConverter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.accessibility.AccessibilityActionConverter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.accessibility.AccessibilityActionRecorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.accessibility.AccessibilityActionRecorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.EventFormatException { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.EventFormatException$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventRecorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventRecorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventToAutoFileRecorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventToAutoFileRecorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventToRootAutomatorRecorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventToRootAutomatorRecorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventToSendEventJsRecorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.InputEventToSendEventJsRecorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.TouchRecorder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.record.inputevent.TouchRecorder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.storage.LocalStorage { public <init>(...); public *; }
-keep class org.autojs.autojs.core.storage.LocalStorage$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.BaseEvent { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.BaseEvent$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.BiMap { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.BiMap$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.BiMaps { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.BiMaps$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.JsViewHelper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.JsViewHelper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.ViewExtras { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.ViewExtras$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ImageViewAttributes { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ImageViewAttributes$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.TextViewAttributes { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.TextViewAttributes$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ViewAttributeDelegate { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ViewAttributeDelegate$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ViewAttributes { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ViewAttributes$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ViewAttributesFactory { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.attribute.ViewAttributesFactory$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.dialog.BlockedMaterialDialog { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.dialog.BlockedMaterialDialog$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.dialog.JsDialog { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.dialog.JsDialog$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.dialog.JsDialogBuilder { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.dialog.JsDialogBuilder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.DynamicLayoutInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.DynamicLayoutInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.Exceptions { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.Exceptions$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ImageLoader { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ImageLoader$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.InflateContext { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.InflateContext$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.LayoutInflaterDelegate { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.LayoutInflaterDelegate$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ResourceParser { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ResourceParser$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ShouldCallOnFinishInflate { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ShouldCallOnFinishInflate$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ViewCreator { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.ViewCreator$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.BaseViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.BaseViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.DatePickerInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.DatePickerInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.FrameLayoutInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.FrameLayoutInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ImageViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ImageViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.JsGridViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.JsGridViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.JsImageViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.JsImageViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.JsListViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.JsListViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.LinearLayoutInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.LinearLayoutInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ProgressBarInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ProgressBarInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.RadioGroupInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.RadioGroupInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.SpinnerInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.SpinnerInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.TabLayoutInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.TabLayoutInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.TextViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.TextViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.TimePickerInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.TimePickerInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ToolbarInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ToolbarInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ViewGroupInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ViewGroupInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ViewInflater { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.inflaters.ViewInflater$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Colors { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Colors$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Dimensions { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Dimensions$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Drawables { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Drawables$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Gravities { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Gravities$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Ids { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Ids$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Res { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Res$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Strings { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.Strings$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.ValueMapper { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.inflater.util.ValueMapper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.nativeview.NativeView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.nativeview.NativeView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.nativeview.ViewPrototype { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.nativeview.ViewPrototype$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsButton { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsButton$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsEditText { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsEditText$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsFrameLayout { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsFrameLayout$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsGridView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsGridView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsImageView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsImageView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsLinearLayout { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsLinearLayout$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsListView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsListView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsRelativeLayout { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsRelativeLayout$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsSpinner { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsSpinner$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsTabLayout { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsTabLayout$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsTextView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsTextView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsToolbar { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsToolbar$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsViewPager { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsViewPager$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsWebView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.widget.JsWebView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.xml.AttributeHandler { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.xml.AttributeHandler$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.xml.NodeHandler { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.xml.NodeHandler$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.xml.XmlConverter { public <init>(...); public *; }
-keep class org.autojs.autojs.core.ui.xml.XmlConverter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.web.InjectableWebClient { public <init>(...); public *; }
-keep class org.autojs.autojs.core.web.InjectableWebClient$* { public <init>(...); public *; }
-keep class org.autojs.autojs.core.web.InjectableWebView { public <init>(...); public *; }
-keep class org.autojs.autojs.core.web.InjectableWebView$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.JavaScriptEngine { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.JavaScriptEngine$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.LoopBasedJavaScriptEngine { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.LoopBasedJavaScriptEngine$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.RhinoJavaScriptEngine { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.RhinoJavaScriptEngine$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.RootAutomatorEngine { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.RootAutomatorEngine$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngine { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngine$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineFactory { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineFactory$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineManager { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineManager$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineService { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineService$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineServiceBuilder { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.ScriptEngineServiceBuilder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.encryption.AdvancedEncryptionStandard { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.encryption.AdvancedEncryptionStandard$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.encryption.ScriptEncryption { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.encryption.ScriptEncryption$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.module.AssetAndUrlModuleSourceProvider { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.module.AssetAndUrlModuleSourceProvider$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.module.UrlModuleSourceProvider { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.module.UrlModuleSourceProvider$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.preprocess.AbstractProcessor { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.preprocess.AbstractProcessor$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.preprocess.MultiLinePreprocessor { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.preprocess.MultiLinePreprocessor$* { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.preprocess.Preprocessor { public <init>(...); public *; }
-keep class org.autojs.autojs.engine.preprocess.Preprocessor$* { public <init>(...); public *; }
-keep class org.autojs.autojs.event.BackPressedHandler { public <init>(...); public *; }
-keep class org.autojs.autojs.event.BackPressedHandler$* { public <init>(...); public *; }
-keep class org.autojs.autojs.event.EventDispatcher { public <init>(...); public *; }
-keep class org.autojs.autojs.event.EventDispatcher$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ExecutionConfig { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ExecutionConfig$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.LoopedBasedJavaScriptExecution { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.LoopedBasedJavaScriptExecution$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.RunnableScriptExecution { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.RunnableScriptExecution$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecuteActivity { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecuteActivity$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecution { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecution$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecutionListener { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecutionListener$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecutionObserver { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecutionObserver$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecutionTask { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.ScriptExecutionTask$* { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.SimpleScriptExecutionListener { public <init>(...); public *; }
-keep class org.autojs.autojs.execution.SimpleScriptExecutionListener$* { public <init>(...); public *; }
-keep class org.autojs.autojs.groundwork.WrapContentLinearLayoutManager { public <init>(...); public *; }
-keep class org.autojs.autojs.groundwork.WrapContentLinearLayoutManager$* { public <init>(...); public *; }
-keep class org.autojs.autojs.inrt.launch.MD5 { public <init>(...); public *; }
-keep class org.autojs.autojs.inrt.launch.MD5$* { public <init>(...); public *; }
-keep class org.autojs.autojs.io.ByteBufferBackedInputStream { public <init>(...); public *; }
-keep class org.autojs.autojs.io.ByteBufferBackedInputStream$* { public <init>(...); public *; }
-keep class org.autojs.autojs.io.ByteBufferBackedOutputStream { public <init>(...); public *; }
-keep class org.autojs.autojs.io.ByteBufferBackedOutputStream$* { public <init>(...); public *; }
-keep class org.autojs.autojs.io.ConcatReader { public <init>(...); public *; }
-keep class org.autojs.autojs.io.ConcatReader$* { public <init>(...); public *; }
-keep class org.autojs.autojs.io.EFile { public <init>(...); public *; }
-keep class org.autojs.autojs.io.EFile$* { public <init>(...); public *; }
-keep class org.autojs.autojs.io.Zip { public <init>(...); public *; }
-keep class org.autojs.autojs.io.Zip$* { public <init>(...); public *; }
-keep class org.autojs.autojs.lang.ThreadCompat { public <init>(...); public *; }
-keep class org.autojs.autojs.lang.ThreadCompat$* { public <init>(...); public *; }
-keep class org.autojs.autojs.net.AutoHttpURLConnection { public <init>(...); public *; }
-keep class org.autojs.autojs.net.AutoHttpURLConnection$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PFile { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PFile$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PFileInterface { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PFileInterface$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PFiles { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PFiles$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PRandomAccessBinaryFile { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PRandomAccessBinaryFile$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PReadableBinaryFile { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PReadableBinaryFile$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PReadableTextFile { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PReadableTextFile$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PWritableTextFile { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.PWritableTextFile$* { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.UncheckedIOException { public <init>(...); public *; }
-keep class org.autojs.autojs.pio.UncheckedIOException$* { public <init>(...); public *; }
-keep class org.autojs.autojs.project.BuildInfo { public <init>(...); public *; }
-keep class org.autojs.autojs.project.BuildInfo$* { public <init>(...); public *; }
-keep class org.autojs.autojs.project.LaunchConfig { public <init>(...); public *; }
-keep class org.autojs.autojs.project.LaunchConfig$* { public <init>(...); public *; }
-keep class org.autojs.autojs.project.ProjectConfig { public <init>(...); public *; }
-keep class org.autojs.autojs.project.ProjectConfig$* { public <init>(...); public *; }
-keep class org.autojs.autojs.project.ProjectLauncher { public <init>(...); public *; }
-keep class org.autojs.autojs.project.ProjectLauncher$* { public <init>(...); public *; }
-keep class org.autojs.autojs.project.ScriptConfig { public <init>(...); public *; }
-keep class org.autojs.autojs.project.ScriptConfig$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.AndroidClassLoader { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.AndroidClassLoader$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.AndroidContextFactory { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.AndroidContextFactory$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.AutoJsContext { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.AutoJsContext$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.BindingNativeJavaObject { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.BindingNativeJavaObject$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.InterruptibleAndroidContextFactory { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.InterruptibleAndroidContextFactory$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.NativeJavaClassWithPrototype { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.NativeJavaClassWithPrototype$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.NativeJavaObjectWithPrototype { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.NativeJavaObjectWithPrototype$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.NoSecurityController { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.NoSecurityController$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.ProxyJavaObject { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.ProxyJavaObject$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.ProxyObject { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.ProxyObject$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.RhinoAndroidHelper { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.RhinoAndroidHelper$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.TokenStream { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.TokenStream$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.TopLevelScope { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.TopLevelScope$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.continuation.Continuation { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.continuation.Continuation$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.DebugCallback { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.DebugCallback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.DebugCallbackInternal { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.DebugCallbackInternal$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.Debugger { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.Debugger$* { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.Dim { public <init>(...); public *; }
-keep class org.autojs.autojs.rhino.debug.Dim$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.ScriptBridges { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.ScriptBridges$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.ScriptRuntime { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.ScriptRuntime$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.accessibility.AccessibilityConfig { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.accessibility.AccessibilityConfig$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.AbstractConsole { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.AbstractConsole$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.AbstractShell { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.AbstractShell$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.AppUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.AppUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Console { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Console$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Device { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Device$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Dialogs { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Dialogs$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Engines { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Engines$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Events { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Events$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Files { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Files$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Floaty { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Floaty$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Images { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Images$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Media { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Media$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Plugins { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Plugins$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.ProcessShell { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.ProcessShell$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.ScreenMetrics { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.ScreenMetrics$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.ScriptPromiseAdapter { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.ScriptPromiseAdapter$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Sensors { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Sensors$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Shell { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Shell$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Threads { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Threads$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Timers { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.Timers$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.UI { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.api.UI$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.exception.ScriptEnvironmentException { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.exception.ScriptEnvironmentException$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.exception.ScriptException { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.exception.ScriptException$* { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.exception.ScriptInterruptedException { public <init>(...); public *; }
-keep class org.autojs.autojs.runtime.exception.ScriptInterruptedException$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.AutoFileSource { public <init>(...); public *; }
-keep class org.autojs.autojs.script.AutoFileSource$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.EncryptedScriptFileHeader { public <init>(...); public *; }
-keep class org.autojs.autojs.script.EncryptedScriptFileHeader$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.JavaScriptFileSource { public <init>(...); public *; }
-keep class org.autojs.autojs.script.JavaScriptFileSource$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.JavaScriptSource { public <init>(...); public *; }
-keep class org.autojs.autojs.script.JavaScriptSource$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.JsBeautifier { public <init>(...); public *; }
-keep class org.autojs.autojs.script.JsBeautifier$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.ScriptSource { public <init>(...); public *; }
-keep class org.autojs.autojs.script.ScriptSource$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.SequenceScriptSource { public <init>(...); public *; }
-keep class org.autojs.autojs.script.SequenceScriptSource$* { public <init>(...); public *; }
-keep class org.autojs.autojs.script.StringScriptSource { public <init>(...); public *; }
-keep class org.autojs.autojs.script.StringScriptSource$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Callback { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Callback$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Consumer { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Consumer$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Func1 { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Func1$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.IntentExtras { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.IntentExtras$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.LimitedHashMap { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.LimitedHashMap$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.MapBuilder { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.MapBuilder$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.SimpleCache { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.SimpleCache$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.SparseArrayEntries { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.SparseArrayEntries$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.StateObserver { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.StateObserver$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Supplier { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.Supplier$* { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.UiHandler { public <init>(...); public *; }
-keep class org.autojs.autojs.tool.UiHandler$* { public <init>(...); public *; }
-keep class org.autojs.autojs.ui.widget.DrawerAutoClose { public <init>(...); public *; }
-keep class org.autojs.autojs.ui.widget.DrawerAutoClose$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ArrayUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ArrayUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.AssetsCache { public <init>(...); public *; }
-keep class org.autojs.autojs.util.AssetsCache$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ClipboardUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ClipboardUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.DeveloperUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.DeveloperUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.DialogUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.DialogUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.IntentUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.IntentUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.MimeTypesUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.MimeTypesUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.NetworkUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.NetworkUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.Objects { public <init>(...); public *; }
-keep class org.autojs.autojs.util.Objects$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ProcessUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ProcessUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.SdkVersionUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.SdkVersionUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.TextUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.TextUtils$* { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ViewUtils { public <init>(...); public *; }
-keep class org.autojs.autojs.util.ViewUtils$* { public <init>(...); public *; }

# MimeUtil2 is the superclass of the script-visible Mime object and loads
# detectors reflectively; R8 stripped it and ScriptRuntime init died with
# NoClassDefFoundError on device (2026-12-24 R8 matrix).
-keep class eu.medsea.mimeutil.** { *; }

# Trime vendored IME (GPL-3.0): JNI + reflection, keep names
-keep class com.osfans.trime.** { *; }
-dontwarn android.hardware.fingerprint.FingerprintManager
-dontwarn com.osfans.trime.**
