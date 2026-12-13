package com.yg.stickersnap;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.projection.MediaProjection;

/**
 * 采集中枢：Activity / FloatBallService / CaptureService 三方共享状态。
 * 全部字段 volatile，跨线程可见。
 */
public final class CaptureBridge {

    private CaptureBridge() {}

    /** MediaProjection 实例，由 MainActivity 授权后写入，进程内复用。 */
    public static volatile MediaProjection projection;

    /** CaptureService 是否在推帧。 */
    public static volatile boolean running;

    /** 选区（屏幕坐标，px）。默认屏幕中部一块方形。 */
    public static final Rect selection = new Rect(0, 0, 300, 300);

    /** 选区是否由用户自定义过。 */
    public static volatile boolean selectionCustomized;

    /** 环形缓冲。 */
    public static volatile RingFrameBuffer buffer;

    /** 缓冲参数。 */
    public static volatile int maxFrames = 60;
    public static volatile int minIntervalMs = 66;   // ≈15 fps 入库

    /** 虚拟显示尺寸，随屏幕比例算，见 CaptureService.computeVirtualSize()。 */
    public static volatile int virtW = 540;
    public static volatile int virtH = 1188;

    /** 诊断：实际收到的帧间隔 (ms)，最近 60 次。 */
    public static final long[] frameIntervals = new long[60];
    public static volatile int frameIntervalIdx;
    public static volatile long frameCount;

    public static void ensureBuffer() {
        if (buffer == null) {
            buffer = new RingFrameBuffer(maxFrames, minIntervalMs);
        }
    }

    public static void reset() {
        if (buffer != null) buffer.clear();
        frameCount = 0;
        frameIntervalIdx = 0;
        for (int i = 0; i < frameIntervals.length; i++) frameIntervals[i] = 0;
    }

    /** 平均帧间隔，0 表示还没数据。 */
    public static float avgIntervalMs() {
        long sum = 0;
        int n = 0;
        for (long v : frameIntervals) {
            if (v > 0) { sum += v; n++; }
        }
        return n == 0 ? 0f : (float) sum / n;
    }

    public static Bitmap latestFrame() {
        RingFrameBuffer b = buffer;
        return b == null ? null : b.latest();
    }
}
