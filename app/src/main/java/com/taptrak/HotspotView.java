package com.taptrak;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * A screenshot fitted to the view, with its tap targets drawn over it when asked, the way a
 * design tool shows a prototype's hotspots. Reports taps on a target and sideways swipes.
 */
public class HotspotView extends View {

    interface Listener {
        void onTarget(RunReport.Element element);
        void onSwipe(int direction);   // +1 next, -1 previous
    }

    private Bitmap bitmap;
    private int shotWidth, shotHeight;
    private final List<RunReport.Element> elements = new ArrayList<>();
    private boolean showTargets;
    private Listener listener;
    private final RectF image = new RectF();
    private final RectF box = new RectF();
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint number = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final GestureDetector gestures;

    public HotspotView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2 * density);
        number.setColor(0xFFFFFFFF);
        number.setTextSize(11 * density);
        number.setTextAlign(Paint.Align.CENTER);
        number.setFakeBoldText(true);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) { return true; }

            @Override
            public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (a == null || listener == null) return false;
                float dx = b.getX() - a.getX();
                if (Math.abs(dx) > 80 * density && Math.abs(dx) > Math.abs(b.getY() - a.getY())) {
                    listener.onSwipe(dx < 0 ? 1 : -1);
                    return true;
                }
                return false;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (!showTargets || listener == null) return false;
                RunReport.Element hit = null;
                float hitArea = Float.MAX_VALUE;
                for (RunReport.Element el : elements) {
                    map(el, box);
                    float area = box.width() * box.height();
                    // The smallest target under the finger: a button inside a row, not the row.
                    if (box.contains(e.getX(), e.getY()) && area < hitArea) {
                        hit = el;
                        hitArea = area;
                    }
                }
                if (hit != null) listener.onTarget(hit);
                return hit != null;
            }
        });
    }

    void setListener(Listener listener) { this.listener = listener; }

    void show(Bitmap bitmap, RunReport.Entry entry) {
        this.bitmap = bitmap;
        shotWidth = entry.shotWidth > 0 ? entry.shotWidth : bitmap == null ? 1 : bitmap.getWidth();
        shotHeight = entry.shotHeight > 0 ? entry.shotHeight : bitmap == null ? 1 : bitmap.getHeight();
        elements.clear();
        elements.addAll(entry.elements);
        invalidate();
    }

    void setShowTargets(boolean show) {
        showTargets = show;
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return gestures.onTouchEvent(event) || super.onTouchEvent(event);
    }

    /** Where a target sits on screen, from its bounds in the screenshot. */
    private void map(RunReport.Element el, RectF out) {
        float s = image.width() / shotWidth;
        out.set(image.left + el.bounds[0] * s, image.top + el.bounds[1] * s,
                image.left + el.bounds[2] * s, image.top + el.bounds[3] * s);
        out.intersect(image);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float pad = 12 * density;
        float w = getWidth() - 2 * pad, h = getHeight();
        float ratio = shotHeight / (float) Math.max(1, shotWidth);
        float iw = Math.min(w, h / ratio), ih = iw * ratio;
        float left = (getWidth() - iw) / 2, top = (h - ih) / 2;
        image.set(left, top, left + iw, top + ih);
        if (bitmap != null) canvas.drawBitmap(bitmap, null, image, imagePaint);
        if (!showTargets) return;
        int n = 1;
        float r = 9 * density;
        for (RunReport.Element el : elements) {
            int color = el.target >= 0 ? getContext().getColor(R.color.viewer_hotspot)
                    : el.inPlace ? getContext().getColor(R.color.viewer_hotspot_in_place)
                    : getContext().getColor(R.color.viewer_hotspot_untried);
            map(el, box);
            fill.setColor(color & 0x00FFFFFF | 0x33000000);
            stroke.setColor(color);
            float c = 6 * density;
            canvas.drawRoundRect(box, c, c, fill);
            canvas.drawRoundRect(box, c, c, stroke);
            badge.setColor(color | 0xFF000000);
            float bx = Math.max(image.left + r, box.left), by = Math.max(image.top + r, box.top);
            canvas.drawCircle(bx, by, r, badge);
            canvas.drawText(String.valueOf(n++), bx, by + number.getTextSize() / 3, number);
        }
    }
}
