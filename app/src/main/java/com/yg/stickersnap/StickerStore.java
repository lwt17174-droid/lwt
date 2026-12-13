package com.yg.stickersnap;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.util.Log;

import java.io.OutputStream;

/**
 * 落盘：PNG / GIF 写进系统相册，不申请任何存储权限（Android 10+ scoped storage）。
 * 目录：Pictures/取表情/
 */
public final class StickerStore {

    private static final String TAG = "StickerStore";
    public static final String ALBUM = "取表情";

    private StickerStore() {}

    public static final class Result {
        public final boolean ok;
        public final String message;
        public final Uri uri;
        Result(boolean ok, String msg, Uri u) { this.ok = ok; message = msg; uri = u; }
    }

    // ---------------------------------------------------------- PNG

    public static Result savePng(Context ctx, Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return new Result(false, "空图", null);
        String name = "stk_" + System.currentTimeMillis() + ".png";
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/" + ALBUM);
            }

            ContentResolver cr = ctx.getContentResolver();
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return new Result(false, "插入失败", null);

            OutputStream os = cr.openOutputStream(uri);
            if (os == null) return new Result(false, "打开输出失败", null);
            boolean ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            os.flush();
            os.close();

            if (!ok) { cr.delete(uri, null, null); return new Result(false, "编码失败", null); }
            return new Result(true, "已存 PNG " + bmp.getWidth() + "x" + bmp.getHeight(), uri);
        } catch (Throwable t) {
            Log.e(TAG, "savePng", t);
            return new Result(false, "保存异常: " + t.getMessage(), null);
        }
    }

    // ---------------------------------------------------------- GIF

    public static Result saveGif(Context ctx, byte[] gif, int w, int h, int frames) {
        if (gif == null || gif.length == 0) return new Result(false, "GIF 为空", null);
        String name = "stk_" + System.currentTimeMillis() + ".gif";
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/gif");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/" + ALBUM);
            }

            ContentResolver cr = ctx.getContentResolver();
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return new Result(false, "插入失败", null);

            OutputStream os = cr.openOutputStream(uri);
            if (os == null) return new Result(false, "打开输出失败", null);
            os.write(gif);
            os.flush();
            os.close();

            return new Result(true,
                    "已存 GIF " + w + "x" + h + " " + frames + "帧 " + (gif.length / 1024) + "KB", uri);
        } catch (Throwable t) {
            Log.e(TAG, "saveGif", t);
            return new Result(false, "保存异常: " + t.getMessage(), null);
        }
    }

    // ---------------------------------------------------------- 震动反馈

    public static void buzz(Context ctx, boolean longBuzz) {
        Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator()) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(longBuzz ? 60 : 25, 90));
            } else {
                v.vibrate(longBuzz ? 60 : 25);
            }
        } catch (Throwable ignored) {}
    }
}
