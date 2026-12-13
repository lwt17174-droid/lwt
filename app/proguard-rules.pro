# 保留无障碍服务（反射加载，名字被混淆会失效）
-keep class com.yg.stickersnap.StickerA11yService { *; }
-keep class com.yg.stickersnap.CaptureService { *; }
-keep class com.yg.stickersnap.FloatBallService { *; }
-keep class com.yg.stickersnap.MainActivity { *; }

# Android 四大组件不混淆
-keep public class * extends android.app.Service
-keep public class * extends android.app.Activity
