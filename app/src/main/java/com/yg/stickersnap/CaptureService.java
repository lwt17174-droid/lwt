package com.yg.stickersnap;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;

/**
 * 持续采帧服务。
 *
 * 与 v0.1 的根本区别：
 *   旧 = AccessibilityService.takeScreenshot()，每次只回一帧，平台节流 333ms → 3fps
 *   新 = MediaProjection → VirtualDisplay → ImageReader，持续回调，满帧率
 *
 * 一次授权，VirtualDisplay 常驻不销毁，进程活着就一直推帧。
 */
public class CaptureService extends Service {

    private static final String TAG = "CaptureService";
    private static final String CH_ID = "cap";
    private static final int NOTI_ID = 1001;

    public static final String EXTRA_RESULT_CODE = "rc";
    public static final String EXTRA_DATA = "data";

    /** 选区裁出来后最大边长，超过就缩放，防止内存爆。 */
    public static final int MAX_SIDE = 400;
    /** 虚拟显示短边，越小越省电省内存。 */
    public static final int VIRT_SHORT = 540;

    private ImageReader reader;
    private VirtualDisplay vd;
    private MediaProjection projection;
    private HandlerThread thread;
    private Handler handler;
    private long lastFrameTs = 0L;

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override public void onStop() {
            Log.w(TAG, "projection stopped by system/user");
            CaptureBridge.running = false;
            release();
            stopSelf();
        }
    };

    // ------------------------------------------------------------ 生命周期

    @Override public void onCreate() {
        super.onCreate();
        startForegroundCompat();
        thread = new HandlerThread("cap-thread");
        thread.start();
        handler = new Handler(thread.getLooper());
        CaptureBridge.ensureBuffer();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;

        if (intent.hasExtra(EXTRA_DATA)) {
            int rc = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            if (data != null) {
                MediaProjectionManager mpm =
                        (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                try {
                    MediaProjection p = mpm.getMediaProjection(rc, data);
                    if (p != null) attach(p);
                } catch (Throwable t) {
                    Log.e(TAG, "getMediaProjection failed", t);
                }
            }
        } else if (CaptureBridge.projection != null && reader == null) {
            attach(CaptureBridge.projection);
        }
        return START_STICKY;
    }

    public void attach(MediaProjection p) {
        if (reader != null) return;
        this.projection = p;
        CaptureBridge.projection = p;
        p.registerCallback(projectionCallback, handler);
        computeVirtualSize();
        startCapture();
        CaptureBridge.running = true;
    }

    private void computeVirtualSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int sw = dm.widthPixels, sh = dm.heightPixels;
        int w, h;
        if (sw <= sh) { w = VIRT_SHORT; h = Math.round(VIRT_SHORT * (float) sh / sw); }
        else          { h = VIRT_SHORT; w = Math.round(VIRT_SHORT * (float) sw / sh); }
        CaptureBridge.virtW = w & ~1;   // 保证偶数
        CaptureBridge.virtH = h & ~1;
        // 首次使用时给个合理的默认选区：屏幕中部偏上
        if (!CaptureBridge.selectionCustomized) {
            int side = Math.min(sw, sh) / 3;
            int cx = sw / 2, cy = (int) (sh * 0.35f);
            CaptureBridge.selection.set(cx - side / 2, cy - side / 2,
                    cx + side / 2, cy + side / 2);
        }
    }

    private void startCapture() {
        if (reader != null || projection == null) return;
        final int vw = CaptureBridge.virtW, vh = CaptureBridge.virtH;

        reader = ImageReader.newInstance(vw, vh, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override public void onImageAvailable(ImageReader r) {
                handleFrame(r);
            }
        }, handler);

        vd = projection.createVirtualDisplay(
                "sticker-cap", vw, vh, 160,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, handler);

        Log.i(TAG, "capture started " + vw + "x" + vh);
    }

    // ------------------------------------------------------------ 收帧

    private void handleFrame(ImageReader r) {
        Image img = null;
        Bitmap full = null;
        Bitmap raw = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;

            Image.Plane plane = img.planes[0];
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int w = img.getWidth(), h = img.getHeight();
            int rowPadding = rowStride - pixelStride * w;

            int bw = w + rowPadding / pixelStride;
            raw = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888);
            raw.copyPixelsFromBuffer(plane.getBuffer());
            full = Bitmap.createBitmap(raw, 0, 0, w, h);

            Rect c = mapSelection(w, h);

            Bitmap cut = Bitmap.createBitmap(full, c.left, c.top, c.width(), c.height());
            if (cut.getWidth() > MAX_SIDE || cut.getHeight() > MAX_SIDE) {
                float s = Math.min(MAX_SIDE / (float) cut.getWidth(),
                                   MAX_SIDE / (float) cut.getHeight());
                int nw = Math.max(1, Math.round(cut.getWidth() * s));
                int nh = Math.max(1, Math.round(cut.getHeight() * s));
                Bitmap sc = Bitmap.createScaledBitmap(cut, nw, nh, true);
                if (sc != cut) cut.recycle();
                cut = sc;
            }

            long now = SystemClock.elapsedRealtime();
            CaptureBridge.frameCount++;
            if (lastFrameTs != 0L) {
                int i = CaptureBridge.frameIntervalIdx % CaptureBridge.frameIntervals.length;
                CaptureBridge.frameIntervals[i] = now - lastFrameTs;
                CaptureBridge.frameIntervalIdx = i + 1;
            }
            lastFrameTs = now;

            CaptureBridge.ensureBuffer();
            CaptureBridge.buffer.push(cut, now);

        } catch (Throwable t) {
            Log.e(TAG, "frame error", t);
        } finally {
            if (img != null) img.close();
            if (full != null && !full.isRecycled()) full.recycle();
            if (raw != null && !raw.isRecycled()) raw.recycle();
        }
    }

    /** 屏幕坐标 → 虚拟显示坐标 */
    private Rect mapSelection(int vw, int vh) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float sx = vw / (float) dm.widthPixels;
        float sy = vh / (float) dm.heightPixels;

        Rect s = CaptureBridge.selection;
        int l = Math.round(s.left * sx);
        int t = Math.round(s.top * sy);
        int rr = Math.round(s.right * sx);
        int bb = Math.round(s.bottom * sy);

        l = clamp(l, 0, vw - 2);
        t = clamp(t, 0, vh - 2);
        rr = clamp(rr, l + 1, vw);
        bb = clamp(bb, t + 1, vh);
        return new Rect(l, t, rr, bb);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ------------------------------------------------------------ 释放

    private void release() {
        if (vd != null) { vd.release(); vd = null; }
        if (reader != null) { reader.close(); reader = null; }
        if (projection != null) {
            try { projection.unregisterCallback(projectionCallback); } catch (Throwable ignored) {}
            try { projection.stop(); } catch (Throwable ignored) {}
            projection = null;
        }
        CaptureBridge.projection = null;
    }

    @Override public void onDestroy() {
        release();
        if (thread != null) { thread.quitSafely(); thread = null; }
        CaptureBridge.running = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ------------------------------------------------------------ 通知

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CH_ID, "取图服务", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n = new Notification.Builder(this, CH_ID)
                .setContentTitle("取表情运行中")
                .setContentText("悬浮球可快速截图")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTI_ID, n);
        }
    }
}
