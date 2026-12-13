package com.yg.stickersnap;

import android.graphics.Bitmap;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * GIF 合成：静动判定 / 循环检测 / 编码。
 *
 * 全部纯 Java 实现，不依赖任何第三方库，dex 增量约 20KB。
 */
public final class GifBuilder {

    private static final String TAG = "GifBuilder";

    /** 一帧里变化的像素超过这个比例就算动图 */
    public static final float ANIM_THRESHOLD = 0.008f;

    private GifBuilder() {}

    // ---------------------------------------------------------- 判定

    /** 静态 or 动态。稀疏采样，300x300 约 1~2 ms。 */
    public static boolean isAnimated(List<Bitmap> frames) {
        if (frames == null || frames.size() < 3) return false;
        int total = 0, diff = 0;
        Bitmap base = frames.get(0);
        for (int i = 1; i < frames.size(); i++) {
            Bitmap f = frames.get(i);
            if (f.getWidth() != base.getWidth() || f.getHeight() != base.getHeight()) return true;
            for (int y = 0; y < base.getHeight(); y += 4) {
                for (int x = 0; x < base.getWidth(); x += 4) {
                    if (base.getPixel(x, y) != f.getPixel(x, y)) diff++;
                    total++;
                }
            }
        }
        if (total == 0) return false;
        return (float) diff / total > ANIM_THRESHOLD;
    }

    // ---------------------------------------------------------- 循环检测

    /**
     * 时间自相关找周期。
     * D(L) = 1/(N-L) * Σ MAD(F_t, F_t+L)
     * 取第一个「明显低于左右邻居」的局部极小值，避免误判成 2L。
     *
     * @return int[]{startIndex, frameCount}；没找到循环返回 {0, n}
     */
    public static int[] detectLoop(List<Bitmap> frames) {
        int n = frames.size();
        if (n < 8) return new int[]{0, n};

        int[] span = pickFrames(frames, 15, 66);
        int start = span[0], step = span[1], m = span[2];
        if (m < 8) return new int[]{0, n};

        List<Bitmap> small = new ArrayList<>(m);
        for (int i = 0; i < m; i++) {
            int idx = start + i * step;
            if (idx >= n) break;
            small.add(Bitmap.createScaledBitmap(frames.get(idx), 64, 64, true));
        }
        m = small.size();
        if (m < 8) {
            for (Bitmap b : small) if (!b.isRecycled()) b.recycle();
            return new int[]{0, n};
        }

        int maxLag = Math.max(3, (int) (m * 0.5));
        double[] d = new double[maxLag + 1];
        for (int lag = 2; lag <= maxLag; lag++) {
            double sum = 0;
            int cnt = 0;
            for (int t = 0; t + lag < m; t++) {
                sum += mad(small.get(t), small.get(t + lag));
                cnt++;
            }
            d[lag] = cnt == 0 ? Double.MAX_VALUE : sum / cnt;
        }

        int best = 0;
        for (int lag = 3; lag < maxLag; lag++) {
            if (d[lag] <= d[lag - 1] && d[lag] <= d[lag + 1]) {
                double avg = (d[lag - 1] + d[lag + 1]) / 2.0;
                if (d[lag] < avg * 0.90) { best = lag; break; }
            }
        }

        if (best == 0) {
            for (Bitmap b : small) if (!b.isRecycled()) b.recycle();
            return new int[]{0, n};
        }

        // 在最平滑的起点截一个完整循环（对齐回原始帧索引）
        int bestStart = 0;
        double bestMad = Double.MAX_VALUE;
        for (int s = 0; s + best < m; s++) {
            double v = mad(small.get(s), small.get(s + best));
            if (v < bestMad) { bestMad = v; bestStart = s; }
        }

        for (Bitmap b : small) if (!b.isRecycled()) b.recycle();

        int from = start + bestStart * step;
        int cnt = best * step;
        if (from < 0 || from + cnt > n) return new int[]{0, n};
        Log.d(TAG, "loop found: lag=" + best + " start=" + from + " count=" + cnt);
        return new int[]{from, cnt};
    }

    private static double mad(Bitmap a, Bitmap b) {
        long s = 0;
        for (int y = 0; y < a.getHeight(); y += 4) {
            for (int x = 0; x < a.getWidth(); x += 4) {
                int pa = a.getPixel(x, y), pb = b.getPixel(x, y);
                s += Math.abs(((pa >> 16) & 0xFF) - ((pb >> 16) & 0xFF));
                s += Math.abs(((pa >> 8) & 0xFF) - ((pb >> 8) & 0xFF));
                s += Math.abs((pa & 0xFF) - (pb & 0xFF));
            }
        }
        return s;
    }

    // ---------------------------------------------------------- 抽帧

    /**
     * 把原始帧序列抽到目标 fps。
     * @return int[]{起始索引, 步长, 帧数}
     */
    public static int[] pickFrames(List<Bitmap> frames, int targetFps, int srcIntervalMs) {
        int n = frames.size();
        if (srcIntervalMs <= 0) return new int[]{0, 1, n};
        int srcFps = Math.max(1, 1000 / srcIntervalMs);
        int step = Math.max(1, Math.round((float) srcFps / Math.max(1, targetFps)));
        int m = (n + step - 1) / step;
        return new int[]{0, step, m};
    }

    // ---------------------------------------------------------- 编码

    /** 6×6×6 = 216 色固定调色板 + 索引 0 透明。 */
    public static byte[] encode(List<Bitmap> frames, int delayCs) {
        if (frames == null || frames.isEmpty()) return null;
        int w = frames.get(0).getWidth();
        int h = frames.get(0).getHeight();
        if (w <= 0 || h <= 0) return null;

        ByteArrayOutputStream bos = new ByteArrayOutputStream(64 * 1024);
        DataOutputStream o = new DataOutputStream(bos);

        try {
            o.writeBytes("GIF89a");
            le16(o, w);
            le16(o, h);
            o.write(0xF7);            // 全局调色板，256 色
            o.write(0);               // 背景色索引
            o.write(0);               // 像素宽高比

            // 调色板：0 = 透明（占位），1..216 = 6x6x6
            o.write(0); o.write(0); o.write(0);
            for (int r = 0; r < 6; r++) {
                for (int g = 0; g < 6; g++) {
                    for (int b = 0; b < 6; b++) {
                        o.write(r * 51); o.write(g * 51); o.write(b * 51);
                    }
                }
            }
            for (int i = 217; i < 256; i++) { o.write(0); o.write(0); o.write(0); }

            // Netscape 循环扩展
            o.write(0x21); o.write(0xFF); o.write(11);
            o.writeBytes("NETSCAPE2.0");
            o.write(3); o.write(1); o.write(0); o.write(0); o.write(0);

            int[] px = new int[w * h];
            for (Bitmap f : frames) {
                if (f == null || f.isRecycled()) continue;

                // 图形控制扩展：透明色 0 + 处置方式 2（恢复背景）
                o.write(0x21); o.write(0xF9); o.write(4);
                o.write(0x09);
                o.write(delayCs & 0xFF);
                o.write((delayCs >> 8) & 0xFF);
                o.write(0);
                o.write(0);

                // 图像描述符
                o.write(0x2C);
                le16(o, 0); le16(o, 0); le16(o, w); le16(o, h);
                o.write(0);

                f.getPixels(px, 0, w, 0, 0, w, h);
                byte[] idx = new byte[w * h];
                for (int i = 0; i < idx.length; i++) {
                    int p = px[i];
                    if (((p >>> 24) & 0xFF) < 128) {
                        idx[i] = 0;
                    } else {
                        int r = (p >> 16) & 0xFF;
                        int g = (p >> 8) & 0xFF;
                        int b = p & 0xFF;
                        idx[i] = (byte) (1 + (r * 6 / 256) * 36 + (g * 6 / 256) * 6 + (b * 6 / 256));
                    }
                }

                o.write(8);           // LZW 最小码长
                lzw(o, idx);
                o.write(0);           // 块终止
            }

            o.write(0x3B);
            o.flush();
        } catch (IOException e) {
            Log.e(TAG, "encode failed", e);
            return null;
        }
        return bos.toByteArray();
    }

    private static void le16(DataOutputStream o, int v) throws IOException {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
    }

    // ---------------------------------------------------------- LZW

    /** 位流写入器：按 255 字节切子块，避免块溢出。 */
    private static final class Bits {
        private final DataOutputStream out;
        private final ByteArrayOutputStream blk = new ByteArrayOutputStream(256);
        private int cur;
        private int bits;

        Bits(DataOutputStream out) { this.out = out; }

        void put(int code, int size) throws IOException {
            cur |= (code << bits);
            bits += size;
            while (bits >= 8) {
                blk.write(cur & 0xFF);
                cur >>>= 8;
                bits -= 8;
                if (blk.size() == 255) flush();
            }
        }

        void flush() throws IOException {
            if (blk.size() == 0) return;
            out.write(blk.size());
            blk.writeTo(out);
            blk.reset();
        }

        void end() throws IOException {
            if (bits > 0) {
                blk.write(cur & 0xFF);
                cur = 0;
                bits = 0;
                if (blk.size() == 255) flush();
            }
            flush();
        }
    }

    private static void lzw(DataOutputStream o, byte[] pix) throws IOException {
        final int CLEAR = 256, EOF = 257;
        int next = 258, codeSize = 9;

        HashMap<Integer, Integer> dict = new HashMap<>(8192);
        Bits bw = new Bits(o);

        bw.put(CLEAR, codeSize);

        int prefix = -1;
        for (byte b : pix) {
            int k = b & 0xFF;
            if (prefix == -1) { prefix = k; continue; }

            int key = (prefix << 8) | k;
            Integer code = dict.get(key);
            if (code != null) { prefix = code; continue; }

            // ① 先用当前码长把 prefix 写出去
            bw.put(prefix, codeSize);

            // ② 再判断是否需要加宽：next 是「下一个待分配的码」
            if (next >= (1 << codeSize)) {
                if (codeSize < 12) {
                    codeSize++;
                } else {
                    bw.put(CLEAR, codeSize);
                    dict.clear();
                    next = EOF + 1;
                    codeSize = 9;
                }
            }

            // ③ 最后才分配新码
            dict.put(key, next);
            next++;
            prefix = k;
        }

        if (prefix >= 0) bw.put(prefix, codeSize);
        bw.put(EOF, codeSize);
        bw.end();
    }
}
