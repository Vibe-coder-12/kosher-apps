# Android 15 calls this; the Android version the store is built with doesn't know it yet
-keepclassmembers class org.kosherapps.DownloadService { public void onTimeout(int, int); }
