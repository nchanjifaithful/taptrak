package com.taptrak;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One app's captures: a chip per run, the run's totals and sharing, then its screenshots in
 * sections by where they sit in the app (Start, Home, Home › Settings...), with the ones that
 * need a look first. A screenshot opens the viewer.
 */
public class GalleryActivity extends Activity {

    static final String EXTRA_PACKAGE = "package";
    private static final int COLUMNS = 3;

    private List<History.Run> runs = new ArrayList<>();
    private RunReport report;
    private History.Run run;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_gallery);
        findViewById(R.id.galleryBack).setOnClickListener(v -> finish());
        findViewById(R.id.galleryPdf).setOnClickListener(v -> RunExport.share(this, report, true));
        findViewById(R.id.galleryZip).setOnClickListener(v -> RunExport.share(this, report, false));
        findViewById(R.id.galleryReport).setOnClickListener(v -> openReport());
        String pkg = getIntent().getStringExtra(EXTRA_PACKAGE);
        ImageView icon = findViewById(R.id.galleryIcon);
        try {
            icon.setImageDrawable(getPackageManager().getApplicationIcon(pkg));
        } catch (PackageManager.NameNotFoundException | NullPointerException e) {
            icon.setImageResource(R.drawable.ic_launcher);
        }
        new Thread(() -> {
            List<History.Run> found = History.runs(getApplicationContext(), pkg);
            runOnUiThread(() -> {
                runs = found;
                if (runs.isEmpty()) { finish(); return; }
                ((TextView) findViewById(R.id.galleryTitle)).setText(runs.get(0).app);
                bindRuns();
                select(0);
            });
        }, "gallery").start();
    }

    private void bindRuns() {
        LinearLayout chips = findViewById(R.id.galleryRuns);
        chips.removeAllViews();
        int gap = getResources().getDimensionPixelSize(R.dimen.space_s);
        for (int i = 0; i < runs.size(); i++) {
            History.Run r = runs.get(i);
            TextView chip = new TextView(this);
            chip.setText(getString(R.string.gallery_run_chip,
                    DateUtils.formatDateTime(this, r.startedAt, DateUtils.FORMAT_SHOW_DATE
                            | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_SHOW_TIME), r.shots));
            chip.setBackgroundResource(R.drawable.bg_run_chip);
            chip.setTextColor(getColorStateList(R.color.run_chip_text));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), 0, dp(14), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            lp.setMarginEnd(gap);
            chips.addView(chip, lp);
            int index = i;
            chip.setOnClickListener(v -> select(index));
        }
    }

    private void select(int index) {
        LinearLayout chips = findViewById(R.id.galleryRuns);
        for (int i = 0; i < chips.getChildCount(); i++) chips.getChildAt(i).setSelected(i == index);
        History.Run r = runs.get(index);
        new Thread(() -> {
            RunReport loaded;
            Uri reportUri;
            try {
                loaded = RunReport.fromJson(History.read(r.file));
                reportUri = RunExport.reportUri(getApplicationContext(), loaded);
            } catch (Exception e) {
                loaded = null;
                reportUri = null;
            }
            RunReport done = loaded;
            Uri html = reportUri;
            runOnUiThread(() -> {
                if (done == null) return;
                run = r;
                report = done;
                this.reportHtml = html;
                bind();
            });
        }, "gallery-run").start();
    }

    private Uri reportHtml;

    private void bind() {
        ((TextView) findViewById(R.id.galleryEnded)).setText(report.endReason);
        ((TextView) findViewById(R.id.galleryScreens)).setText(String.valueOf(run.screens));
        ((TextView) findViewById(R.id.galleryShots)).setText(String.valueOf(run.shots));
        ((TextView) findViewById(R.id.galleryLook)).setText(String.valueOf(run.needLook));
        findViewById(R.id.galleryReport).setVisibility(reportHtml != null ? View.VISIBLE : View.GONE);

        // Sections: what needs a look, then each branch of the app in the order it was found.
        List<RunReport.Entry> look = new ArrayList<>();
        Map<String, List<RunReport.Entry>> branches = new LinkedHashMap<>();
        for (RunReport.Entry e : report.entries) {
            if (e.shot == null) continue;
            if (e.outcome.needsLook()) look.add(e);
            branches.computeIfAbsent(branch(e.folder), k -> new ArrayList<>()).add(e);
        }
        ArrayList<Integer> order = new ArrayList<>();
        for (List<RunReport.Entry> list : branches.values()) for (RunReport.Entry e : list) order.add(e.id);

        LinearLayout body = findViewById(R.id.galleryBody);
        body.removeAllViews();
        if (!look.isEmpty()) addSection(body, getString(R.string.gallery_need_look), look, order, true);
        for (Map.Entry<String, List<RunReport.Entry>> b : branches.entrySet()) {
            addSection(body, b.getKey(), b.getValue(), order, false);
        }
    }

    /** The first two levels of a screen's folder: "Home", "Home › Settings". */
    private static String branch(String folder) {
        String[] parts = folder.split("/");
        return parts.length > 1 ? parts[0] + " › " + parts[1] : parts[0];
    }

    private void addSection(LinearLayout body, String title, List<RunReport.Entry> entries,
                            ArrayList<Integer> order, boolean warn) {
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(28);
        hp.bottomMargin = dp(12);
        TextView name = new TextView(this, null, 0, R.style.Text_Title);
        name.setText(title);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView count = new TextView(this, null, 0, R.style.Badge);
        count.setText(String.valueOf(entries.size()));
        count.setBackgroundTintList(ColorStateList.valueOf(getColor(warn ? R.color.warning_tint : R.color.surface_muted)));
        count.setTextColor(getColor(warn ? R.color.warning : R.color.text_secondary));
        head.addView(count);
        body.addView(head, hp);

        int width = getResources().getDisplayMetrics().widthPixels - dp(40);
        int gap = dp(10);
        int cell = (width - gap * (COLUMNS - 1)) / COLUMNS;
        LinearLayout row = null;
        for (int i = 0; i < entries.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.bottomMargin = dp(14);
                body.addView(row, rp);
            }
            View c = cell(entries.get(i), cell, order);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(cell, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i % COLUMNS < COLUMNS - 1) cp.setMarginEnd(gap);
            row.addView(c, cp);
        }
    }

    private View cell(RunReport.Entry e, int width, ArrayList<Integer> order) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundResource(android.R.color.transparent);
        c.setForeground(getDrawable(resolve(android.R.attr.selectableItemBackground)));
        ImageView thumb = new ImageView(this);
        thumb.setBackgroundResource(R.drawable.bg_thumb);
        thumb.setClipToOutline(true);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        float ratio = e.shotWidth > 0 ? Math.min(1.6f, e.shotHeight / (float) e.shotWidth) : 1.6f;
        c.addView(thumb, new LinearLayout.LayoutParams(width, Math.round(width * ratio)));
        ShotImages.into(thumb, report.picturesPath, e.folder + "/" + e.shot, Math.max(width, 240));
        TextView title = new TextView(this, null, 0, R.style.Text_Caption);
        title.setText(e.title);
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(6);
        c.addView(title, tp);
        if (e.outcome.label != null) {
            TextView note = new TextView(this, null, 0, R.style.Text_Caption);
            note.setText(e.outcome.label);
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            note.setTextColor(getColor(e.outcome.needsLook() ? R.color.warning : R.color.text_secondary));
            c.addView(note);
        }
        c.setContentDescription(e.title);
        c.setOnClickListener(v -> startActivity(new Intent(this, ViewerActivity.class)
                .putExtra(ViewerActivity.EXTRA_FILE, run.file.getAbsolutePath())
                .putIntegerArrayListExtra(ViewerActivity.EXTRA_ORDER, order)
                .putExtra(ViewerActivity.EXTRA_ID, e.id)));
        return c;
    }

    private void openReport() {
        if (reportHtml == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(reportHtml, "text/html")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_viewer, Toast.LENGTH_LONG).show();
        }
    }

    private int resolve(int attr) {
        TypedValue v = new TypedValue();
        getTheme().resolveAttribute(attr, v, true);
        return v.resourceId;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
