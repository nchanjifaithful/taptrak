package com.taptrak;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The home screen, in two tabs. Capture: the setup checklist (folded away once everything is
 * granted), the app to capture, the last run's result, run settings, and the ways to start.
 * Library: every app captured so far, each opening its runs' screenshots.
 */
public class MainActivity extends Activity implements Crawler.Listener {

    private static final int REQ_PROJECTION = 1001;
    private static final int REQ_PERMISSION = 1002;
    private static final int REQ_PICK_APP = 1003;

    private static final String PREFS = "taptrak";
    private static final String KEY_PACKAGE = "package";
    private static final String KEY_LABEL = "label";
    private static final String KEY_LIMIT = "max_screenshots";
    private static final String KEY_ASKED_NOTIFICATIONS = "asked_notifications";
    private static final String KEY_FULL_PAGE = "full_page";
    private static final String KEY_CLIPS = "clips";
    private static final String KEY_NO_LIMIT = "no_limit";
    private static final String KEY_EVERY_ITEM = "every_item";

    private static final int LIMIT_DEFAULT = 10000;
    private static final String STATE_LIBRARY = "library";

    private SharedPreferences prefs;
    private View rowAccessibility, rowCapture, rowNotifications, rowStorage;
    private ImageView targetIcon;
    private TextView targetName, targetPackage, setupHint;
    private View resultCard;
    private TextView resultSummary, resultPath;
    private Button startButton;
    private EditText limitInput;
    private android.widget.CompoundButton optionNoLimit, optionEveryItem, optionFullPage, optionClips;
    private Button resumeButton, fromHereButton;
    private View captureTab, libraryTab, captureActions, setupSection, readyBadge;
    private boolean showingLibrary;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().setNavigationBarColor(getColor(R.color.surface));   // continues the bottom bar
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        rowAccessibility = findViewById(R.id.rowAccessibility);
        rowCapture = findViewById(R.id.rowCapture);
        rowNotifications = findViewById(R.id.rowNotifications);
        rowStorage = findViewById(R.id.rowStorage);
        targetIcon = findViewById(R.id.targetIcon);
        targetName = findViewById(R.id.targetName);
        targetPackage = findViewById(R.id.targetPackage);
        limitInput = findViewById(R.id.limitInput);
        setupHint = findViewById(R.id.setupHint);
        resultCard = findViewById(R.id.resultCard);
        resultSummary = findViewById(R.id.resultSummary);
        resultPath = findViewById(R.id.resultPath);
        startButton = findViewById(R.id.startButton);
        resumeButton = findViewById(R.id.resumeButton);
        fromHereButton = findViewById(R.id.fromHereButton);
        optionNoLimit = findViewById(R.id.optionNoLimit);
        optionNoLimit.setChecked(prefs.getBoolean(KEY_NO_LIMIT, false));
        optionNoLimit.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean(KEY_NO_LIMIT, on).apply();
            bindLimit();
        });
        findViewById(R.id.optionNoLimitRow).setOnClickListener(v -> optionNoLimit.toggle());
        optionEveryItem = findViewById(R.id.optionEveryItem);
        optionEveryItem.setChecked(prefs.getBoolean(KEY_EVERY_ITEM, false));
        optionEveryItem.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(KEY_EVERY_ITEM, on).apply());
        findViewById(R.id.optionEveryItemRow).setOnClickListener(v -> optionEveryItem.toggle());
        optionFullPage = findViewById(R.id.optionFullPage);
        optionClips = findViewById(R.id.optionClips);
        optionFullPage.setChecked(prefs.getBoolean(KEY_FULL_PAGE, true));
        optionClips.setChecked(prefs.getBoolean(KEY_CLIPS, false));
        optionFullPage.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(KEY_FULL_PAGE, on).apply());
        optionClips.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(KEY_CLIPS, on).apply());
        findViewById(R.id.optionFullPageRow).setOnClickListener(v -> optionFullPage.toggle());
        findViewById(R.id.optionClipsRow).setOnClickListener(v -> optionClips.toggle());
        resumeButton.setOnClickListener(v -> startRun(true, false));
        fromHereButton.setOnClickListener(v -> startRun(false, true));

        rowAccessibility.setOnClickListener(v -> {
            if (CrawlerAccessibilityService.instance == null) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });
        rowCapture.setOnClickListener(v -> {
            if (ScreenCaptureService.instance == null) requestProjection();
        });
        rowNotifications.setOnClickListener(v -> requestNotifications());
        rowStorage.setOnClickListener(v -> requestPermissions(
                new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION));
        findViewById(R.id.targetCard).setOnClickListener(v -> {
            if (!Crawler.isActive()) {
                startActivityForResult(new Intent(this, AppPickerActivity.class), REQ_PICK_APP);
            }
        });
        findViewById(R.id.resultOpen).setOnClickListener(v -> openLastShot());
        findViewById(R.id.resultReport).setOnClickListener(v -> openReport());
        findViewById(R.id.exportPdf).setOnClickListener(v -> RunExport.share(this, Crawler.lastReport, true));
        findViewById(R.id.exportZip).setOnClickListener(v -> RunExport.share(this, Crawler.lastReport, false));
        startButton.setOnClickListener(v -> onPrimaryAction());

        captureTab = findViewById(R.id.captureTab);
        libraryTab = findViewById(R.id.libraryTab);
        captureActions = findViewById(R.id.captureActions);
        setupSection = findViewById(R.id.setupSection);
        readyBadge = findViewById(R.id.readyBadge);
        findViewById(R.id.navCapture).setOnClickListener(v -> showTab(false));
        findViewById(R.id.navLibrary).setOnClickListener(v -> showTab(true));
        showTab(savedInstanceState != null && savedInstanceState.getBoolean(STATE_LIBRARY));

        limitInput.setText(String.valueOf(prefs.getInt(KEY_LIMIT, LIMIT_DEFAULT)));

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) rowNotifications.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) rowStorage.setVisibility(View.GONE);
        bindRowText(rowAccessibility, R.string.setup_accessibility);
        bindRowText(rowCapture, R.string.setup_capture);
        bindRowText(rowNotifications, R.string.setup_notifications);
        bindRowText(rowStorage, R.string.setup_storage);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(STATE_LIBRARY, showingLibrary);
    }

    private void showTab(boolean library) {
        showingLibrary = library;
        captureTab.setVisibility(library ? View.GONE : View.VISIBLE);
        captureActions.setVisibility(library ? View.GONE : View.VISIBLE);
        libraryTab.setVisibility(library ? View.VISIBLE : View.GONE);
        // On Capture the start buttons and the bar are one panel, with the hairline above both.
        findViewById(R.id.bottomNav).setBackgroundResource(library ? R.drawable.bg_nav : R.color.surface);
        findViewById(R.id.navCapture).setSelected(!library);
        findViewById(R.id.navLibrary).setSelected(library);
        if (library) bindLibrary();
    }

    /** Lists the apps in the history, each with its latest screenshots. */
    private void bindLibrary() {
        Context app = getApplicationContext();
        new Thread(() -> {
            java.util.List<History.App> apps = History.apps(app);
            runOnUiThread(() -> showLibrary(apps));
        }, "library").start();
    }

    private void showLibrary(java.util.List<History.App> apps) {
        android.view.ViewGroup list = findViewById(R.id.libraryList);
        list.removeAllViews();
        findViewById(R.id.libraryEmpty).setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
        android.view.LayoutInflater inflater = getLayoutInflater();
        int gap = getResources().getDimensionPixelSize(R.dimen.space_s);
        for (History.App a : apps) {
            View card = inflater.inflate(R.layout.item_library_app, list, false);
            ((TextView) card.findViewById(R.id.libName)).setText(a.label);
            History.Run last = a.runs.get(0);
            String runs = getResources().getQuantityString(R.plurals.runs, a.runs.size(), a.runs.size());
            String shots = getResources().getQuantityString(R.plurals.screenshots, a.shots(), a.shots());
            ((TextView) card.findViewById(R.id.libMeta)).setText(getString(R.string.library_app_meta,
                    runs, shots, ago(last.endedAt)));
            ImageView icon = card.findViewById(R.id.libIcon);
            try {
                icon.setImageDrawable(getPackageManager().getApplicationIcon(a.pkg));
            } catch (PackageManager.NameNotFoundException e) {
                icon.setImageResource(R.drawable.ic_launcher);   // uninstalled since
            }
            android.widget.LinearLayout strip = card.findViewById(R.id.libStrip);
            for (int i = 0; i < 4; i++) {
                ImageView thumb = new ImageView(this);
                android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                        0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1);
                if (i < 3) lp.setMarginEnd(gap);
                thumb.setLayoutParams(lp);
                thumb.setBackgroundResource(R.drawable.bg_thumb);
                thumb.setClipToOutline(true);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                if (i < last.preview.size()) ShotImages.into(thumb, last.picturesPath, last.preview.get(i), 240);
                else thumb.setVisibility(View.INVISIBLE);
                strip.addView(thumb);
            }
            card.setOnClickListener(v -> startActivity(new Intent(this, GalleryActivity.class)
                    .putExtra(GalleryActivity.EXTRA_PACKAGE, a.pkg)));
            list.addView(card);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        Crawler.addListener(this);
        onCrawlerChanged();
    }

    @Override
    protected void onStop() {
        Crawler.removeListener(this);
        super.onStop();
    }

    @Override
    public void onCrawlerChanged() {
        boolean accessibility = CrawlerAccessibilityService.instance != null;
        boolean capture = ScreenCaptureService.instance != null;
        boolean storage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                || hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE);

        bindRowState(rowAccessibility, accessibility, R.string.setup_accessibility_hint);
        bindRowState(rowCapture, capture, R.string.setup_capture_hint);
        bindRowState(rowStorage, storage, R.string.setup_storage_hint);
        bindRowState(rowNotifications,
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                        || hasPermission(Manifest.permission.POST_NOTIFICATIONS),
                R.string.setup_notifications_hint);

        String pkg = prefs.getString(KEY_PACKAGE, null);
        bindTarget(pkg);

        boolean active = Crawler.isActive();
        boolean granted = accessibility && capture && storage;
        boolean ready = granted && pkg != null;
        // Setup is only in the way once everything is granted.
        setupSection.setVisibility(granted ? View.GONE : View.VISIBLE);
        readyBadge.setVisibility(ready && !active ? View.VISIBLE : View.GONE);
        int saved = pkg == null ? 0 : CrawlerAccessibilityService.savedRunScreens(this, pkg);
        startButton.setText(active ? R.string.action_stop
                : saved > 0 ? R.string.action_start_new : R.string.action_start);
        startButton.setBackgroundResource(active ? R.drawable.bg_button_danger : R.drawable.bg_button_primary);
        startButton.setEnabled(active || ready);
        findViewById(R.id.moreActions).setVisibility(active ? View.GONE : View.VISIBLE);
        resumeButton.setVisibility(saved > 0 ? View.VISIBLE : View.GONE);
        if (saved > 0) resumeButton.setText(getResources().getQuantityString(R.plurals.action_resume, saved, saved));
        resumeButton.setEnabled(ready);
        fromHereButton.setEnabled(ready);
        if (showingLibrary && !active) bindLibrary();
        optionNoLimit.setEnabled(!active);
        optionEveryItem.setEnabled(!active);
        optionFullPage.setEnabled(!active);
        optionClips.setEnabled(!active);
        bindLimit();

        if (active) {
            setupHint.setText(Crawler.statusText);
        } else if (!accessibility || !capture || !storage) {
            setupHint.setText(R.string.hint_finish_setup);
        } else if (pkg == null) {
            setupHint.setText(R.string.hint_choose_app);
        } else {
            setupHint.setText(getString(R.string.hint_saves_to,
                    ScreenshotStore.displayPath(prefs.getString(KEY_LABEL, pkg))));
        }

        String summary = Crawler.lastSummary;
        resultCard.setVisibility(summary != null && !active ? View.VISIBLE : View.GONE);
        if (summary != null) {
            // The reason the run ended; the counts go in the tiles below it.
            int cut = summary.indexOf('\n');
            resultSummary.setText(cut < 0 ? summary : summary.substring(0, cut));
            ((TextView) findViewById(R.id.resultShots)).setText(String.valueOf(Crawler.shotCount));
            ((TextView) findViewById(R.id.resultFolders)).setText(String.valueOf(Crawler.folderCount));
            ((TextView) findViewById(R.id.resultDuplicates)).setText(String.valueOf(Crawler.duplicatesSkipped));
            // The run's own app, which may not be the one chosen now.
            String runPkg = Crawler.targetPackage;
            boolean unfinished = runPkg != null && !runPkg.isEmpty()
                    && CrawlerAccessibilityService.savedRunScreens(this, runPkg) > 0;
            ((TextView) findViewById(R.id.resultTitle)).setText(runPkg == null || runPkg.equals(pkg)
                    ? getString(R.string.section_result)
                    : getString(R.string.section_result_app, Crawler.targetLabel));
            TextView badge = findViewById(R.id.resultBadge);
            badge.setText(unfinished ? R.string.result_badge_unfinished : R.string.result_badge_done);
            badge.setTextColor(getColor(unfinished ? R.color.warning : R.color.success));
            badge.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    getColor(unfinished ? R.color.warning_tint : R.color.success_tint)));
            String report = Crawler.lastReportPath;
            resultPath.setText(report == null ? ScreenshotStore.displayPath(Crawler.targetLabel)
                    : ScreenshotStore.displayPath(Crawler.targetLabel) + "\n"
                            + getString(R.string.result_report_path, report));
            findViewById(R.id.resultReport).setVisibility(Crawler.lastReportUri != null ? View.VISIBLE : View.GONE);
            findViewById(R.id.resultExport).setVisibility(Crawler.lastReport != null ? View.VISIBLE : View.GONE);
            findViewById(R.id.resultOpen).setVisibility(Crawler.lastShotUri != null ? View.VISIBLE : View.GONE);
        }
    }

    private void onPrimaryAction() {
        CrawlerAccessibilityService service = CrawlerAccessibilityService.instance;
        if (service == null) return;
        if (Crawler.isActive()) {
            service.stopCrawl();
            return;
        }
        startRun(false, false);
    }

    /** Starts a run: fresh, continuing the last stopped one, or from a screen you open. */
    private void startRun(boolean resume, boolean fromHere) {
        CrawlerAccessibilityService service = CrawlerAccessibilityService.instance;
        if (service == null || Crawler.isActive()) return;
        Crawler.fromHere = fromHere;
        Crawler.everyItem = optionEveryItem.isChecked();
        Crawler.fullPage = optionFullPage.isChecked();
        Crawler.recordClips = optionClips.isChecked();
        Crawler.targetPackage = prefs.getString(KEY_PACKAGE, "");
        Crawler.targetLabel = prefs.getString(KEY_LABEL, Crawler.targetPackage);
        Crawler.noLimit = optionNoLimit.isChecked();
        if (Crawler.noLimit) {
            Crawler.maxShots = Integer.MAX_VALUE;
        } else {
            Crawler.maxShots = readLimit();
            prefs.edit().putInt(KEY_LIMIT, Crawler.maxShots).apply();
            limitInput.setText(String.valueOf(Crawler.maxShots));
        }
        service.startCrawl(resume);
        moveTaskToBack(true);
    }

    private void bindTarget(String pkg) {
        if (pkg == null) {
            targetIcon.setImageResource(R.drawable.ic_launcher);
            targetName.setText(R.string.target_none);
            targetPackage.setText(R.string.target_none_hint);
            return;
        }
        targetName.setText(prefs.getString(KEY_LABEL, pkg));
        targetPackage.setText(pkg);
        try {
            Drawable icon = getPackageManager().getApplicationIcon(pkg);
            targetIcon.setImageDrawable(icon);
        } catch (PackageManager.NameNotFoundException e) {
            // The app was uninstalled since it was chosen.
            prefs.edit().remove(KEY_PACKAGE).remove(KEY_LABEL).apply();
            bindTarget(null);
        }
    }

    private void bindRowText(View row, int title) {
        ((TextView) row.findViewById(R.id.rowTitle)).setText(title);
    }

    private void bindRowState(View row, boolean done, int hint) {
        ImageView icon = row.findViewById(R.id.rowIcon);
        icon.setImageResource(done ? R.drawable.ic_check : R.drawable.ic_dot_outline);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                getColor(done ? R.color.success : R.color.text_tertiary)));
        icon.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                getColor(done ? R.color.success_tint : R.color.surface_muted)));
        ((TextView) row.findViewById(R.id.rowSubtitle)).setText(done ? R.string.setup_done : hint);
        row.findViewById(R.id.rowChevron).setVisibility(done ? View.GONE : View.VISIBLE);
    }

    /** The limit field is set aside while the whole app is to be explored. */
    private void bindLimit() {
        boolean noLimit = optionNoLimit.isChecked();
        limitInput.setEnabled(!noLimit && !Crawler.isActive());
        limitInput.setAlpha(noLimit ? 0.5f : 1f);
        if (noLimit) {
            limitInput.setText("");
            limitInput.setHint(R.string.limit_none);
        } else if (limitInput.getText().length() == 0) {
            limitInput.setText(String.valueOf(prefs.getInt(KEY_LIMIT, LIMIT_DEFAULT)));
        }
    }

    /** "just now" for the last minute, then "5 minutes ago", "yesterday" and so on. */
    private CharSequence ago(long time) {
        long now = System.currentTimeMillis();
        if (now - time < android.text.format.DateUtils.MINUTE_IN_MILLIS) return getString(R.string.just_now);
        return android.text.format.DateUtils.getRelativeTimeSpanString(time, now,
                android.text.format.DateUtils.MINUTE_IN_MILLIS);
    }

    private int readLimit() {
        try {
            return Math.max(1, Integer.parseInt(limitInput.getText().toString().trim()));
        } catch (NumberFormatException e) {
            return prefs.getInt(KEY_LIMIT, LIMIT_DEFAULT); // Empty or too long to be a real limit.
        }
    }

    private boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || hasPermission(Manifest.permission.POST_NOTIFICATIONS)) return;
        // Android stops showing the prompt after a refusal, so send later taps to Settings.
        if (prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)) {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } else {
            prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMISSION);
        }
    }

    private void requestProjection() {
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        onCrawlerChanged();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                Intent svc = new Intent(this, ScreenCaptureService.class)
                        .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                        .putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc);
                } else {
                    startService(svc);
                }
            } else {
                Toast.makeText(this, R.string.capture_denied, Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_PICK_APP && resultCode == RESULT_OK && data != null) {
            prefs.edit()
                    .putString(KEY_PACKAGE, data.getStringExtra(AppPickerActivity.EXTRA_PACKAGE))
                    .putString(KEY_LABEL, data.getStringExtra(AppPickerActivity.EXTRA_LABEL))
                    .apply();
            onCrawlerChanged();
        }
    }

    private void openReport() {
        Uri uri = Crawler.lastReportUri;
        if (uri == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "text/html")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, getString(R.string.no_browser, Crawler.lastReportPath), Toast.LENGTH_LONG).show();
        }
    }

    private void openLastShot() {
        Uri uri = Crawler.lastShotUri;
        if (uri == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "image/png")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_viewer, Toast.LENGTH_LONG).show();
        }
    }
}
