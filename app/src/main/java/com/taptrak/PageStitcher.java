package com.taptrak;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;

import java.util.ArrayList;
import java.util.List;

/**
 * Joins the frames of a page scrolled step by step into one tall image. Each step's distance is
 * found by matching pixel rows inside the scrolling area; what sits outside it (a title bar, a
 * bottom bar) is taken once, from the first and last frames.
 */
final class PageStitcher {

    /** Output width: full-length pages get long, so they're kept to a sensible size. */
    static final int OUT_WIDTH = 720;
    /** Longest page kept, in output pixels. */
    static final int MAX_OUT_HEIGHT = 14000;
    /** Share of matching rows needed to trust a scroll distance. */
    private static final float MIN_MATCH = 0.92f;
    /** The overlap between frames must be at least this share of the scrolling area. */
    private static final float MIN_OVERLAP = 0.12f;
    /** Brightness samples taken across each row, leaving out the scrollbar at the right edge. */
    private static final int SAMPLES = 64;
    private static final float RIGHT_MARGIN = 0.05f;
    /** Most a sample may differ, and still match: smooths over anti-aliasing and fades. */
    private static final int TOLERANCE = 10;
    /** Fixed bars are looked for in steps of this many rows. */
    private static final int TRIM_STEP = 4;

    private final Rect area;
    private final int width;
    private final int height;
    private final float scale;
    private final List<Bitmap> strips = new ArrayList<>();
    private Bitmap first;
    private Bitmap last;
    private byte[][] lastRows;
    private int outHeight;
    /** Rows at the bottom of the scrolling area that stay put, such as a bar drawn over the list. */
    private int fixedBottom = -1;
    private final int coveredBottom;

    /**
     * {@code area} is the scrolling area, in the frames' pixels. {@code coveredBottom} rows at
     * its bottom are known to be covered, by the system navigation bar for one.
     */
    PageStitcher(Bitmap firstFrame, Rect area, int coveredBottom) {
        this.coveredBottom = Math.max(0, coveredBottom);
        this.width = firstFrame.getWidth();
        this.height = firstFrame.getHeight();
        this.area = new Rect(Math.max(0, area.left), Math.max(0, area.top),
                Math.min(width, area.right), Math.min(height, area.bottom));
        this.scale = Math.min(1f, OUT_WIDTH / (float) width);
        this.first = firstFrame;
        this.last = firstFrame;
        this.lastRows = rowSignatures(firstFrame);
        this.outHeight = Math.round(height * scale);
    }

    /**
     * Adds the next frame. Returns how many pixels the page moved, or 0 when it didn't move or the
     * distance couldn't be trusted, in which case the frame isn't used.
     */
    int add(Bitmap frame) {
        if (frame.getWidth() != width || frame.getHeight() != height) return 0;
        byte[][] rows = rowSignatures(frame);
        int[] trims = new int[2];
        int shift = findShift(lastRows, rows, trims);
        if (shift <= 0) return 0;
        if (fixedBottom < 0) fixedBottom = Math.max(trims[1], coveredBottom);
        int end = area.bottom - fixedBottom;
        if (end - shift < area.top) return 0;
        Bitmap strip = Bitmap.createBitmap(frame, 0, end - shift, width, shift);
        Bitmap small = scaled(strip);
        if (small != strip) strip.recycle();
        strips.add(small);
        outHeight += small.getHeight();
        if (last != first) last.recycle();
        last = frame;
        lastRows = rows;
        return shift;
    }

    boolean full() { return outHeight >= MAX_OUT_HEIGHT; }

    boolean grew() { return !strips.isEmpty(); }

    /** The joined page. Recycles the frames and strips it was given. */
    Bitmap compose() {
        int end = area.bottom - Math.max(0, fixedBottom);
        int footer = height - end;
        int footerOut = Math.round(footer * scale);
        int outW = Math.round(width * scale);
        int total = Math.min(MAX_OUT_HEIGHT + footerOut, outHeight + footerOut);
        Bitmap out = Bitmap.createBitmap(outW, total, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Rect dst = new Rect();
        int y = Math.round(end * scale);
        dst.set(0, 0, outW, y);
        c.drawBitmap(first, new Rect(0, 0, width, end), dst, null);
        for (Bitmap s : strips) {
            if (y >= total - footerOut) { s.recycle(); continue; }
            c.drawBitmap(s, 0, y, null);
            y += s.getHeight();
            s.recycle();
        }
        if (footer > 0) {
            dst.set(0, total - footerOut, outW, total);
            c.drawBitmap(last, new Rect(0, end, width, height), dst, null);
        }
        if (last != first) last.recycle();
        first.recycle();
        strips.clear();
        return out;
    }

    /** Recycles everything without composing. */
    void discard() {
        for (Bitmap s : strips) s.recycle();
        strips.clear();
        if (last != first) last.recycle();
        first.recycle();
    }

    private Bitmap scaled(Bitmap b) {
        if (scale >= 1f) return b;
        int h = Math.max(1, Math.round(b.getHeight() * scale));
        return Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * scale), h, true);
    }

    /** Brightness samples for each pixel row of the scrolling area. */
    private byte[][] rowSignatures(Bitmap b) {
        int w = area.width();
        int used = Math.max(SAMPLES, Math.round(w * (1 - RIGHT_MARGIN)));
        int[] line = new int[w];
        byte[][] sig = new byte[area.height()][SAMPLES];
        for (int y = 0; y < sig.length; y++) {
            b.getPixels(line, 0, w, area.left, area.top + y, w, 1);
            for (int s = 0; s < SAMPLES; s++) {
                int c = line[Math.min(w - 1, s * used / SAMPLES)];
                sig[y][s] = (byte) ((((c >> 16) & 0xFF) * 3 + ((c >> 8) & 0xFF) * 6 + (c & 0xFF)) / 10);
            }
        }
        return sig;
    }

    static boolean same(byte[] a, byte[] b) {
        for (int i = 0; i < a.length; i++) {
            if (Math.abs((a[i] & 0xFF) - (b[i] & 0xFF)) > TOLERANCE) return false;
        }
        return true;
    }

    /** A coarse key for a row, for finding rows that may match quickly. */
    private static long key(byte[] row) {
        long h = 17;
        for (byte v : row) h = 31 * h + ((v & 0xFF) >> 5);
        return h;
    }

    /**
     * How many of the new frame's distinct rows match the old frame's rows d further down, where
     * at least {@link #MIN_MATCH} of them do; 0 otherwise. A row may sit a pixel off, as text
     * lines snap to whole pixels after a fractional scroll. Up to a quarter of the area at its
     * top and bottom may be left out, for bars that stay put while the list moves under them;
     * {@code trims} gets how many rows were left out at each end.
     */
    private static int score(byte[][] before, byte[][] after, int d, int[] trims) {
        int h = Math.min(before.length, after.length);
        int n = h - d;
        int minOverlap = Math.max(8, Math.round(h * MIN_OVERLAP));
        if (n < minOverlap) return 0;
        int[] distinct = new int[n + 1], matched = new int[n + 1];
        for (int i = 0; i < n; i++) {
            boolean counts = i == 0 || !same(after[i], after[i - 1]);   // plain rows prove nothing
            distinct[i + 1] = distinct[i] + (counts ? 1 : 0);
            boolean match = counts && (same(before[i + d], after[i])
                    || same(before[i + d - 1 >= 0 ? i + d - 1 : 0], after[i])
                    || (i + d + 1 < before.length && same(before[i + d + 1], after[i])));
            matched[i + 1] = matched[i] + (match ? 1 : 0);
        }
        int limit = Math.min(h / 4, n);
        int best = 0;
        trims[0] = trims[1] = 0;
        for (int t0 = 0; t0 <= limit; t0 += TRIM_STEP) {
            for (int t1 = 0; t1 <= Math.min(limit, n - t0); t1 += TRIM_STEP) {
                if (n - t0 - t1 < minOverlap) break;
                int c = distinct[n - t1] - distinct[t0];
                if (c < minOverlap / 4) continue;
                int m = matched[n - t1] - matched[t0];
                if (m >= MIN_MATCH * c && m > best) { best = m; trims[0] = t0; trims[1] = t1; }
            }
        }
        return best;
    }

    /**
     * The distance d that best lines up the new frame's top rows with the old frame's rows d
     * further down. Rows of plain background match anywhere, so only rows that differ from their
     * neighbour count.
     */
    static int findShift(byte[][] before, byte[][] after, int[] trims) {
        int h = Math.min(before.length, after.length);
        int minOverlap = Math.max(8, Math.round(h * MIN_OVERLAP));
        int[] t = new int[2];
        // Nothing moved: the frames match as they stand.
        if (score(before, after, 0, t) > 0) return 0;

        // Candidate distances: vote with every distinct new row for the old rows that look alike.
        java.util.Map<Long, List<Integer>> where = new java.util.HashMap<>();
        for (int j = 0; j < h; j++) {
            where.computeIfAbsent(key(before[j]), k -> new ArrayList<>()).add(j);
        }
        int[] votes = new int[h];
        for (int i = 0; i < h; i++) {
            if (i > 0 && same(after[i], after[i - 1])) continue;
            List<Integer> js = where.get(key(after[i]));
            if (js == null || js.size() > 40) continue;            // common rows say little
            for (int j : js) if (j > i) votes[j - i]++;
        }
        int best = 0;
        int bestScore = 0;
        for (int round = 0; round < 6; round++) {
            int d = 0;
            for (int k = 1; k <= h - minOverlap; k++) if (votes[k] > votes[d]) d = k;
            if (d == 0 || votes[d] == 0) break;
            // Check the neighbours too: a row's coarse key can differ from its match's.
            for (int dd = Math.max(1, d - 2); dd <= Math.min(h - minOverlap, d + 2); dd++) {
                int s = score(before, after, dd, t);
                if (s > bestScore) { bestScore = s; best = dd; trims[0] = t[0]; trims[1] = t[1]; }
                votes[dd] = 0;
            }
        }
        return bestScore > 0 ? best : 0;
    }
}
