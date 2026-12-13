package com.yg.stickersnap;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 悬浮球（三态交互）
 *
 *   单击   → 抓当前帧 → PNG
 *   长按   → 松手时取「按下前 3 秒」→ 自动判静动 → PNG / GIF
 *   双击   → 进入/退出选区编辑（拖动框身移动，拖右下角缩放）
 */
public class FloatBallService extends Service {

    private static final String TAG = "FloatBall";
    private static final int LONG_PRESS_MS = 450;
    private static final int DOUBLE_GAP_MS = 260;
    private static final long CAPTURE_SPAN_MS = 3000;

    private WindowManager wm;
    private TextView ball;
    private WindowManager.LayoutParams ballLp;
    private SelectionView selView;
    private WindowManager.LayoutParams selLp;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private long downAt = 0L;
    private long lastTapAt = 0L;
    private boolean dragged = false;
    private boolean longMode = false;
    private float downRawX, downRawY;
    private int startX, startY;

    private Runnable longPressRunnable;
    private Runnable pendingTap;

    private int sw, sh;

    // ------------------------------------------------------------ 生命周期

    @Override public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        sw = dm.widthPixels;
        sh = dm.heightPixels;
        showBall();
    }

    @Override public void onDestroy() {
        super.onDestroy();
        if (pendingTap != null) ui.removeCallbacks(pendingTap);
        if (longPressRunnable != null) ui.removeCallbacks(longPressRunnable);
        try { if (ball != null) wm.removeView(ball); } catch (Throwable ignored) {}
        try { if (selView != null) wm.removeView(selView); } catch (Throwable ignored) {}
        io.shutdown();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ------------------------------------------------------------ 悬浮球

    private void showBall() {
        int size = dp(48);
        ball = new TextView(this);
        ball.setText("取");
        ball.setTextSize(15);
        ball.setTextColor(Color.WHITE);
        ball.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xCC1F1F24);
        bg.setStroke(dp(2), 0xFF4CE0B3);
        ball.setBackground(bg);
        ball.setAlpha(0.92f);

        ballLp = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        ballLp.gravity = Gravity.TOP | Gravity.START;
        ballLp.x = sw - size - dp(12);
        ballLp.y = sh / 3;

        ball.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                return onBallTouch(e);
            }
        });

        wm.addView(ball, ballLp);
    }

    private boolean onBallTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downAt = System.currentTimeMillis();
                dragged = false;
                longMode = false;
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                startX = ballLp.x;
                startY = ballLp.y;

                longPressRunnable = new Runnable() {
                    @Override public void run() {
                        longMode = true;
                        StickerStore.buzz(FloatBallService.this, true);
                        setBallText("●");
                        setBallColor(0xFFE0543C);
                    }
                };
                ui.postDelayed(longPressRunnable, LONG_PRESS_MS);
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                int dx = (int) (e.getRawX() - downRawX);
                int dy = (int) (e.getRawY() - downRawY);
                if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                    if (!longMode) {
                        dragged = true;
                        ui.removeCallbacks(longPressRunnable);
                    }
                }
                if (dragged) {
                    ballLp.x = clamp(startX + dx, -dp(8), sw - ballLp.width + dp(8));
                    ballLp.y = clamp(startY + dy, 0, sh - ballLp.height);
                    try { wm.updateViewLayout(ball, ballLp); } catch (Throwable ignored) {}
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                ui.removeCallbacks(longPressRunnable);
                resetBallLook();
                long held = System.currentTimeMillis() - downAt;

                if (dragged) {
                    snapToEdge();
                    return true;
                }
                if (longMode || held >= LONG_PRESS_MS) {
                    onLongCapture();
                } else {
                    onTap();
                }
                return true;
            }
        }
        return false;
    }

    private void onTap() {
        long now = System.currentTimeMillis();
        if (now - lastTapAt < DOUBLE_GAP_MS) {
            // 双击
            lastTapAt = 0;
            if (pendingTap != null) { ui.removeCallbacks(pendingTap); pendingTap = null; }
            toggleSelectionEdit();
            return;
        }
        lastTapAt = now;
        pendingTap = new Runnable() {
            @Override public void run() {
                pendingTap = null;
                onSingleCapture();
            }
        };
        ui.postDelayed(pendingTap, DOUBLE_GAP_MS);
    }

    // ------------------------------------------------------------ 抓图

    private void onSingleCapture() {
        if (CaptureBridge.projection == null) { toast("先打开 App 授权屏幕"); return; }
        Bitmap b = CaptureBridge.latestFrame();
        if (b == null || b.isRecycled()) { toast("还没采到画面"); return; }
        final Bitmap copy = b.copy(Bitmap.Config.ARGB_8888, false);
        io.execute(new Runnable() {
            @Override public void run() {
                StickerStore.Result r = StickerStore.savePng(FloatBallService.this, copy);
                copy.recycle();
                ui.post(new Runnable() {
                    @Override public void run() {
                        StickerStore.buzz(FloatBallService.this, false);
                        flash(r.ok ? "✓" : "!");
                        toast(r.message);
                    }
                });
            }
        });
    }

    private void onLongCapture() {
        if (CaptureBridge.projection == null) { toast("先打开 App 授权屏幕"); return; }
        final List<Bitmap> snap;
        RingFrameBuffer buf = CaptureBridge.buffer;
        if (buf == null) { toast("缓冲未就绪"); return; }
        snap = new ArrayList<>(buf.snapshotLast(CAPTURE_SPAN_MS));
        if (snap.isEmpty()) { toast("还没采到画面"); return; }
        toast("处理中… " + snap.size() + " 帧");

        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    boolean anim = GifBuilder.isAnimated(snap);
                    StickerStore.Result r;
                    if (!anim) {
                        Bitmap last = snap.get(snap.size() - 1);
                        r = StickerStore.savePng(FloatBallService.this, last);
                    } else {
                        int[] loop = GifBuilder.detectLoop(snap);
                        int from = Math.min(loop[0], snap.size() - 1);
                        int to = Math.min(snap.size(), from + Math.max(1, loop[1]));
                        List<Bitmap> use = snap.subList(from, to);

                        int[] pick = GifBuilder.pickFrames(use, 15, CaptureBridge.minIntervalMs);
                        List<Bitmap> keep = new ArrayList<>();
                        for (int i = 0; i < pick[2]; i++) {
                            int idx = pick[0] + i * pick[1];
                            if (idx < use.size()) {
                                Bitmap b = use.get(idx);
                                if (b != null && !b.isRecycled()) keep.add(b);
                            }
                        }
                        if (keep.size() > 60) keep = keep.subList(0, 60);

                        if (keep.isEmpty()) {
                            ui.post(new Runnable() {
                                @Override public void run() { toast("没有可用帧"); }
                            });
                            return;
                        }
                        byte[] gif = GifBuilder.encode(keep, 6);
                        r = StickerStore.saveGif(FloatBallService.this, gif,
                                keep.get(0).getWidth(), keep.get(0).getHeight(), keep.size());
                    }
                    final StickerStore.Result fr = r;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            StickerStore.buzz(FloatBallService.this, fr.ok);
                            flash(fr.ok ? "✓" : "!");
                            toast(fr.message);
                        }
                    });
                } catch (Throwable t) {
                    Log.e(TAG, "long capture", t);
                    ui.post(new Runnable() {
                        @Override public void run() { toast("处理失败: " + t.getMessage()); }
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------ 选区编辑

    private void toggleSelectionEdit() {
        if (selView != null) {
            try { wm.removeView(selView); } catch (Throwable ignored) {}
            selView = null;
            CaptureBridge.selectionCustomized = true;
            toast("选区已保存");
            return;
        }
        selView = new SelectionView(this);
        selLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        selLp.gravity = Gravity.TOP | Gravity.START;
        wm.addView(selView, selLp);
        toast("拖动框身移动，拖右下角缩放；再双击完成");
    }

    /** 全屏选区编辑层 */
    private class SelectionView extends View {
        private final Paint dim = new Paint();
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grip = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int mode = 0; // 1=移动 2=缩放
        private float lastX, lastY;

        SelectionView(Context c) {
            super(c);
            dim.setColor(0x77000000);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(2));
            line.setColor(0xFF4CE0B3);
            grip.setColor(0xFF4CE0B3);
            setWillNotDraw(false);
        }

        @Override protected void onDraw(Canvas c) {
            Rect r = CaptureBridge.selection;
            c.drawRect(0, 0, getWidth(), r.top, dim);
            c.drawRect(0, r.bottom, getWidth(), getHeight(), dim);
            c.drawRect(0, r.top, r.left, r.bottom, dim);
            c.drawRect(r.right, r.top, getWidth(), r.bottom, dim);
            c.drawRect(r.left, r.top, r.right, r.bottom, line);
            c.drawCircle(r.right - dp(18), r.bottom - dp(18), dp(14), grip);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getRawX(), y = e.getRawY();
            Rect r = CaptureBridge.selection;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    boolean nearGrip = Math.abs(x - (r.right - dp(18))) < dp(40)
                            && Math.abs(y - (r.bottom - dp(18))) < dp(40);
                    mode = nearGrip ? 2 : 1;
                    lastX = x; lastY = y;
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (x - lastX), dy = (int) (y - lastY);
                    lastX = x; lastY = y;
                    if (mode == 2) {
                        r.right = clamp(r.right + dx, r.left + dp(48), sw);
                        r.bottom = clamp(r.bottom + dy, r.top + dp(48), sh);
                    } else {
                        int w = r.width(), h = r.height();
                        r.left = clamp(r.left + dx, 0, sw - w);
                        r.top = clamp(r.top + dy, 0, sh - h);
                        r.right = r.left + w;
                        r.bottom = r.top + h;
                    }
                    invalidate();
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }
    }

    // ------------------------------------------------------------ 小工具

    private void snapToEdge() {
        int mid = sw / 2;
        ballLp.x = (ballLp.x + ballLp.width / 2 < mid) ? dp(4) : sw - ballLp.width - dp(4);
        try { wm.updateViewLayout(ball, ballLp); } catch (Throwable ignored) {}
    }

    private void resetBallLook() {
        setBallText("取");
        setBallColor(0xCC1F1F24);
    }

    private void setBallText(String s) {
        if (ball != null) ball.setText(s);
    }

    private void setBallColor(int color) {
        if (ball == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        bg.setStroke(dp(2), 0xFF4CE0B3);
        ball.setBackground(bg);
    }

    private void flash(final String text) {
        setBallText(text);
        ui.postDelayed(new Runnable() {
            @Override public void run() { setBallText("取"); }
        }, 700);
    }

    private void toast(String s) {
        try { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
