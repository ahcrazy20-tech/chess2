# Anti-ban: ProGuard/R8 rules for Chess Helper
# Keep JNI native methods and Stockfish engine
-keepclassmembers class com.chesshelper.app.StockfishEngine {
    native <methods>;
}

# Keep JNI bridge classes
-keep class com.chesshelper.app.StockfishEngine { *; }
-keep class com.chesshelper.app.EngineViewModel { *; }
-keep class com.chesshelper.app.EngineAnalysis { *; }
-keep class com.chesshelper.app.TopMove { *; }
-keep class com.chesshelper.app.MoveQuality { *; }
-keep class com.chesshelper.app.DetectionConfidence { *; }
-keep class com.chesshelper.app.BoardPayload { *; }

# Keep WebView JavaScript interface
-keepclassmembers class com.chesshelper.app.ChessWebView$BoardListener {
    <methods>;
}
-keep class com.chesshelper.app.ChessWebView { *; }
-keep class com.chesshelper.app.ChessWebView$BoardListener { *; }

# Keep StealthManager and StealthService
-keep class com.chesshelper.app.StealthManager { *; }
-keep class com.chesshelper.app.StealthManager$StealthListener { *; }
-keep class com.chesshelper.app.StealthService { *; }

# Keep OpeningBook and PgnReader
-keep class com.chesshelper.app.OpeningBook { *; }
-keep class com.chesshelper.app.OpeningBook$Entry { *; }
-keep class com.chesshelper.app.PgnReader { *; }

# Keep SettingsActivity
-keep class com.chesshelper.app.SettingsActivity { *; }

# Keep MainActivity and ChessApplication
-keep class com.chesshelper.app.MainActivity { *; }
-keep class com.chesshelper.app.ChessApplication { *; }
-keep class com.chesshelper.app.RuntimeProtection { *; }

# Keep Kotlin metadata for reflection
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*,EnclosingMethod,InnerClasses,Signature

# Keep Parcelable/Serializable implementations
-keepclassmembers class * implements android.os.Parcelable {
    static ** CREATOR;
}
-keepclassmembers class * implements java.io.Serializable {
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Keep native library names
-keep class com.chesshelper.app.BuildConfig { *; }

# Anti-ban: Keep package structure for reflection/JNI compatibility
# -repackageclasses '' removed to avoid breaking reflection

# Anti-ban: Remove logging in release
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
    public static *** i(...);
    public static *** w(...);
}

# Keep WebView related classes
-keep class org.chromium.** { *; }
-keep class android.webkit.** { *; }

# Keep OkHttp if used
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# Keep Gson/JSON if used
-keep class com.google.gson.** { *; }

# Anti-ban: Don't optimize/obfuscate native method names
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep enum values
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep annotation processors
-keep @interface *
-keep @interface android.support.annotation.*
-keep @interface androidx.annotation.*

# Anti-ban: Remove debug info
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# Keep lambda serialization
-keepclassmembers class * {
    private <methods>;
}

# Anti-ban: Keep classes used via reflection for WebView JS interface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep Room database if used
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao class *

# Keep WorkManager if used
-keep class * extends androidx.work.Worker

# Anti-ban: Prevent deobfuscation of stack traces
-printmapping mapping.txt
-printseeds seeds.txt
-printusage unused.txt