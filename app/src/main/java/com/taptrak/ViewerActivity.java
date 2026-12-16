package com.taptrak;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * A run's screenshots one at a time, full screen. Swipe or use the arrows to move through them
 * in the gallery's order; "Tap targets" draws what TapTrak found to tap, and tapping a target
 * that opens another screen goes there, like clicking through a prototype.
 */
public class ViewerActivity extends Activity implements HotspotView.Listener {

    static final String EXTRA_FILE = "file";
    static final String EXTRA_ORDER = "order";
    static final String EXTRA_ID = "id";
    private static final String STATE_ID = "id";
    private static final String STATE_TARGETS = "targets";

    private RunReport report;
    private final Map<Integer, RunReport.Entry> byId = new HashMap<>();
    private ArrayList<Integer> order;
    private int index;
    private int showing = -1;
    private boolean targets;
    private HotspotView image;
    private TextView targetsButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_viewer);
        image = findViewById(R.id.viewerImage);
        image.setListener(this);
        targetsButton = findViewById(R.id.viewerTargets);
        findViewById(R.id.viewerBack).setOnClickListener(v -> finish());
        findViewById(R.id.viewerPrev).setOnClickListener(v -> onSwipe(-1));
        findViewById(R.id.viewerNext).setOnClickListener(v -> onSwipe(1));
        targetsButton.setOnClickListener(v -> setTargets(!targets));
        order = getIntent().getIntegerArrayListExtra(EXTRA_ORDER);
        if (order == null) order = new ArrayList<>();
        int id = savedInstanceState != null ? savedInstanceState.getInt(STATE_ID)
                : getIntent().getIntExtra(EXTRA_ID, -1);
        targets = savedInstanceState != null && savedInstanceState.getBoolean(STATE_TARGETS);
        try {
            report = RunReport.fromJson(History.read(new File(getIntent().getStringExtra(EXTRA_FILE))));
        } catch (Exception e) {
            finish();
            return;
        }
        for (RunReport.Entry e : report.entries) byId.put(e.id, e);
        setTargets(targets);
        go(Math.max(0, order.indexOf(id)));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (showing >= 0) out.putInt(STATE_ID, showing);
        out.putBoolean(STATE_TARGETS, targets);
    }

    private void setTargets(boolean on) {
        targets = on;
        targetsButton.setSelected(on);
        targetsButton.setText(on ? R.string.viewer_hide_targets : R.string.viewer_targets);
        image.setShowTargets(on);
    }

    private void go(int i) {
        if (order.isEmpty()) return;
        index = (i + order.size()) % order.size();
        show(byId.get(order.get(index)));
    }

    private void show(RunReport.Entry e) {
        if (e == null) return;
        showing = e.id;
        ((TextView) findViewById(R.id.viewerTitle)).setText(e.title);
        ((TextView) findViewById(R.id.viewerPath)).setText(e.folder);
        int at = order.indexOf(e.id);
        ((TextView) findViewById(R.id.viewerCount)).setText(at < 0 ? ""
                : getString(R.string.viewer_count, at + 1, order.size()));
        image.show(null, e);
        int width = getResources().getDisplayMetrics().widthPixels;
        String path = e.folder + "/" + e.shot;
        new Thread(() -> {
            Bitmap b = ShotImages.decode(getApplicationContext(), report.picturesPath, path, width);
            runOnUiThread(() -> {
                if (showing != e.id) return;
                if (b == null) Toast.makeText(this, R.string.gallery_missing, Toast.LENGTH_SHORT).show();
                image.show(b, e);
            });
        }, "viewer").start();
    }

    @Override
    public void onSwipe(int direction) {
        int at = order.indexOf(showing);
        go((at < 0 ? index : at) + direction);
    }

    /**
     * The screen to open for a target: a screen not saved because it looked identical to the one
     * before it opens that one instead.
     */
    private RunReport.Entry shown(RunReport.Entry e) {
        if (e == null || e.shot != null || e.sameAs == null) return e;
        for (RunReport.Entry other : report.entries) {
            if (other.shot != null && e.sameAs.equals(other.title)) return other;
        }
        return e;
    }

    @Override
    public void onTarget(RunReport.Element el) {
        if (el.target >= 0) {
            RunReport.Entry to = shown(byId.get(el.target));
            if (to != null && to.shot != null) {
                show(to);
                return;
            }
            Toast.makeText(this, getString(R.string.viewer_no_shot,
                    to == null ? el.targetTitle : to.title), Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, el.inPlace ? R.string.viewer_in_place : R.string.viewer_not_tried,
                    Toast.LENGTH_SHORT).show();
        }
    }
}
