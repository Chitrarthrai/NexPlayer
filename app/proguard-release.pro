# Release/vapt only (B-14/D7): strip Log.w/e too, so
# logcat is not a credential/IP/filename channel in
# shipped builds. Debug test variant keeps w/e for
# device-round diagnostics (NexLog redacts).
-assumenosideeffects class android.util.Log {
    public static int w(...);
    public static int e(...);
}
