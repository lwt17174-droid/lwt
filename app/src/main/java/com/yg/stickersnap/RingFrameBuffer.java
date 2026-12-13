package com.yg.stickersnap;

import android.graphics.Bitmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 定长环形缓冲：只保留最近 N 帧 / N 毫秒。
 *
 * 设计要点：
 *  - 入队前先按 minIntervalMs 抽帧，避免 60fps 全量入库。
 *  - 出队时 recycle，调用方拿到的 Bitmap 是「借用」，用完整段后由调用方负责 recycle。
 *  - 所有操作 synchronized，采集线程和 UI 线程可并发。
 */
public class RingFrameBuffer {

    private final ArrayDeque<Entry> q = new ArrayDeque<>();
    private final int maxFrames;
    private final long minIntervalMs;
    private long lastTs = 0L;

    static final class Entry {
        final Bitmap bmp;
        final long ts;
        Entry(Bitmap b, long t) { bmp = b; ts = t; }
    }

    public RingFrameBuffer(int maxFrames, int minIntervalMs) {
        this.maxFrames = Math.max(8, maxFrames);
        this.minIntervalMs = Math.max(0, minIntervalMs);
    }

    /** 采集线程调用。bmp 的所有权转移给本缓冲。 */
    public synchronized void push(Bitmap bmp, long ts) {
        if (bmp == null) return;
        if (lastTs != 0L && ts - lastTs < minIntervalMs) {
            bmp.recycle();
            return;
        }
        lastTs = ts;
        q.addLast(new Entry(bmp, ts));
        while (q.size() > maxFrames) {
            Entry e = q.pollFirst();
            if (e != null && !e.bmp.isRecycled()) e.bmp.recycle();
        }
    }

    /** 取最近 ms 毫秒内的帧（不含已回收的）。返回值是借用，调用方负责 recycle。 */
    public synchronized List<Bitmap> snapshotLast(long ms) {
        List<Bitmap> out = new ArrayList<>();
        if (q.isEmpty()) return out;
        long end = q.peekLast().ts;
        long from = end - Math.max(0, ms);
        for (Iterator<Entry> it = q.iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (e.ts >= from && !e.bmp.isRecycled()) out.add(e.bmp);
        }
        return out;
    }

    /** 取最近 ms 毫秒内的帧，连同时间戳。 */
    public synchronized List<Entry> snapshotEntries(long ms) {
        List<Entry> out = new ArrayList<>();
        if (q.isEmpty()) return out;
        long end = q.peekLast().ts;
        long from = end - Math.max(0, ms);
        for (Iterator<Entry> it = q.iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (e.ts >= from) out.add(e);
        }
        return out;
    }

    public synchronized Bitmap latest() {
        Entry e = q.peekLast();
        return (e == null || e.bmp.isRecycled()) ? null : e.bmp;
    }

    public synchronized int size() { return q.size(); }

    public synchronized long spanMs() {
        if (q.size() < 2) return 0;
        return q.peekLast().ts - q.peekFirst().ts;
    }

    public synchronized void clear() {
        while (!q.isEmpty()) {
            Entry e = q.pollFirst();
            if (e != null && !e.bmp.isRecycled()) e.bmp.recycle();
        }
        lastTs = 0L;
    }
}
