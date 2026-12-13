package com.yg.stickersnap;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback;
import android.accessibilityservice.AccessibilityService.ScreenshotResult;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

/**
 * 精准模式（可选）：长按即存。
 *
 * 主链路已经换成 CaptureService（连续采帧），这个服务只在你想要「长按一次就存」
 * 那种零操作体验时才需要开。它不需要录屏授权，但要开无障碍。
 *
 * 如果你 v0.1 里已经有 StickerA11yService + StickerLocator + BgRemover，
 * 直接用你自己的实现覆盖本文件即可，主链路不依赖它。
 */
public class StickerA11yService extends AccessibilityService {

    private static final String TAG = "A11ySticker";
    private long lastAt = 0L;

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_VIEW_LONG_CLICKED) return;
        String pkg = e.getPackageName() == null ? "" : e.getPackageName().toString();
        if (!pkg.startsWith("com.ss.android.ugc.aweme")
                && !pkg.equals("com.smile.gifmaker")
                && !pkg.equals("com.xingin.xhs")
                && !pkg.equals("tv.danmaku.bili")
                && !pkg.equals("com.tencent.mm")) {
            return;
        }

        android.view.accessibility.AccessibilityNodeInfo src = e.getSource();
        if (src == null) return;
        Rect r = new Rect();
        src.getBoundsInScreen(r);

        float d = getResources().getDisplayMetrics().density;
        float w = r.width() / d, h = r.height() / d;
        if (w < 32 || h < 32 || w > 460 || h > 460) return;
        float ratio = w / h;
        if (ratio < 0.4f || ratio > 2.5f) return;

        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastAt < 700) return;
        lastAt = now;

        grab(r);
    }

    private void grab(final Rect r) {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                new TakeScreenshotCallback() {
                    @Override public void onSuccess(ScreenshotResult result) {
                        Bitmap shot = null;
                        try {
                            Bitmap hw = Bitmap.wrapHardwareBuffer(
                                    result.getHardwareBuffer(), result.getColorSpace());
                            shot = hw == null ? null
                                    : hw.copy(Bitmap.Config.ARGB_8888, false);
                        } catch (Throwable t) {
                            Log.e(TAG, "wrap failed", t);
                        } finally {
                            try { result.getHardwareBuffer().close(); } catch (Throwable ignored) {}
                        }
                        if (shot == null) return;

                        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                        float sx = shot.getWidth() / (float) dm.widthPixels;
                        float sy = shot.getHeight() / (float) dm.heightPixels;
                        int l = Math.max(0, Math.round(r.left * sx));
                        int t = Math.max(0, Math.round(r.top * sy));
                        int rr = Math.min(shot.getWidth(), Math.round(r.right * sx));
                        int bb = Math.min(shot.getHeight(), Math.round(r.bottom * sy));
                        if (rr - l < 8 || bb - t < 8) { shot.recycle(); return; }

                        Bitmap cut = Bitmap.createBitmap(shot, l, t, rr - l, bb - t);
                        shot.recycle();

                        StickerStore.Result res = StickerStore.savePng(StickerA11yService.this, cut);
                        cut.recycle();
                        StickerStore.buzz(StickerA11yService.this, false);
                        Log.d(TAG, "long click saved: " + res.message);
                    }

                    @Override public void onFailure(int errorCode) {
                        Log.w(TAG, "takeScreenshot failed " + errorCode);
                    }
                });
    }

    @Override public void onInterrupt() {}
}
