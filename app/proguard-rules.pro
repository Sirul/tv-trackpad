# Keep Shizuku UserService and AIDL IPC interfaces intact under R8
-keep class net.sirul.tvtrackpad.shizuku.MouseUserService { *; }
-keep class net.sirul.tvtrackpad.shizuku.SurfaceFlingerCursorOverlay { *; }
-keep class net.sirul.tvtrackpad.IMouseService { *; }
-keep class net.sirul.tvtrackpad.IMouseService$* { *; }

# Keep Shizuku API & Provider classes
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# Keep HiddenApiBypass
-keep class org.lsposed.hiddenapibypass.** { *; }

# Suppress warnings for hidden Android framework classes accessed via reflection
-dontwarn android.os.ServiceManager
-dontwarn android.hardware.input.IInputManager
-dontwarn android.hardware.input.IInputManager$Stub
-dontwarn android.app.ActivityThread
-dontwarn android.view.SurfaceSession
-dontwarn android.view.DisplayInfo
-dontwarn android.graphics.BLASTBufferQueue
