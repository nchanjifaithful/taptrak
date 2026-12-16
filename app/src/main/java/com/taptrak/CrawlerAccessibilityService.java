package com.taptrak;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Navigation-graph capture engine.
 *
 * <p>Each distinct screen is a node, keyed by its <em>structure</em> (activity, view ids and
 * role skeleton, and which tabs are selected) plus its title, so two settings pages built from
 * one template are still two nodes. Once a list's rows have opened a few pages sharing a layout,
 * the rest of that list leads back to the same detail node instead of a hundred near-identical
 * screens. Each tappable element is an edge. The engine grows a
 * transition graph, always choosing the untried action most likely to reveal a node it hasn't
 * seen, and screenshots a node exactly once.
 *
 * <p>Transition frames are avoided by a settle gate: after every action it waits until
 * accessibility events fall silent, the view tree is stable across consecutive polls, and no
 * progress spinner is showing, then confirms with two still frames before saving. Anything still
 * animating is rejected and retried.
 *
 * <p>Navigation follows the graph: from wherever it is, it taps along the shortest chain of known
 * edges to the nearest screen with work left. When the graph knows no way there it presses Back,
 * and failing that relaunches the app and routes from wherever the app opens, which need not be
 * the first screen it saw (onboarding and sign-in screens usually don't come back).
 *
 * <p>Scope: for testing apps you own or are authorised to test. FLAG_SECURE is not bypassed —
 * protected windows capture blank and are skipped.
 */
public class CrawlerAccessibilityService extends AccessibilityService {

    public static volatile CrawlerAccessibilityService instance;

    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String ANDROID = "android";
    private static final String FOLDER_HOME = "Home";
    /** The first screen, when it isn't the app's tabbed main screen (onboarding, a splash). */
    private static final String FOLDER_START = "Start";
    private static final String FOLDER_SIGN_IN = "Sign-in";
    private static final String FOLDER_DEFAULT = "Screen";
    /** Buttons an app offers on a page that failed to load. */
    private static final java.util.regex.Pattern RETRY = java.util.regex.Pattern.compile(
            "^(retry|try again|reload|refresh|r[ée]essayer|reintentar)$");
    private static final java.util.regex.Pattern ACCOUNT_PROMPT = java.util.regex.Pattern.compile(
            "choose an account|use another account|add another account|continue as|sign in|signing in");

    // Timing.
    private static final long FIRST_STEP_DELAY = 1200;
    private static final long STEP_DELAY = 60;
    private static final long AFTER_BACK_DELAY = 250;
    private static final long WAIT_POLL_DELAY = 500;
    private static final long LOADING_POLL_DELAY = 150;
    /** How long a new screen may show a loading indicator before it's captured as it is. */
    private static final long MAX_LOAD_WAIT = 15000;
    /** The same, for a screen already captured: it's only passed through on the way elsewhere. */
    private static final long MAX_LOAD_WAIT_KNOWN = 3000;
    private static final long AFTER_RETRY_DELAY = 1500;
    /** Retry taps on a page that failed to load, before it's captured with its error. */
    private static final int MAX_ERROR_RETRIES = 1;

    // Settle gate.
    private static final long EVENT_DEBOUNCE = 350;   // a11y events must be silent this long
    private static final long SETTLE_POLL = 100;
    private static final int TREE_STABLE_POLLS = 2;   // equal structural hashes in a row
    private static final long MAX_SETTLE = 4000;      // give up settling (animation/video)
    private static final long PIXEL_QUIET = 120;
    private static final long PIXEL_MAX_WAIT = 1200;
    private static final long CONFIRM_DELAY = 160;    // gap between the two confirmation frames
    private static final int CONFIRM_ATTEMPTS = 6;     // each after the screen goes quiet again
    /** Waited after hiding the panel, so the frame captured no longer shows it. */
    private static final long HIDE_FRAME_GAP = 60;
    // Stillness: frames compared every STILL_STEP pixels; a sample changed if its brightness moved
    // by more than STILL_LUMA, and frames are still if no more than STILL_SHARE of samples did.
    private static final int STILL_STEP = 6;
    private static final int STILL_LUMA = 8;
    private static final float STILL_SHARE = 0.002f;
    private static final int MAX_CAPTURE_FAILS = 3;   // blank/secure screens: stop retrying

    // Exploration bounds.
    private static final int MAX_STEPS = 1000000;
    /** Scrolls on one visit to a screen, looking for elements further down. */
    private static final int MAX_SCROLLS_PER_VISIT = 30;
    // Transition clips.
    private static final long CLIP_LENGTH = 1300;
    private static final long CLIP_FRAME_GAP = 60;
    private static final int MAX_CLIP_FRAMES = 18;
    private static final int CLIP_WIDTH = 432;
    /** Scroll steps joined into one full-length screenshot. */
    private static final int MAX_FULL_PAGE_SCROLLS = 25;
    private static final long FULL_PAGE_SETTLE = 350;
    private static final long SCROLL_BACK_PAUSE = 120;
    private static final int MAX_TAPS_PER_NODE = 400;
    /** Distinct same-layout pages a list's rows may open before the rest count as the same page. */
    private static final int MAX_SAME_TEMPLATE_PAGES = 10;
    /**
     * Of a set of look-alike elements (categories, rows, days), how many may open the same kind
     * of page before the rest are taken as more of the same.
     */
    private static final int SAMPLE_REPEATS = 3;
    private static final int MAX_BACKS_SEARCH = 4;    // Back tries before relaunching
    /** Route taps in a row without new work before the target counts as unreachable. */
    private static final int MAX_ROUTE_TAPS = 40;
    private static final int MAX_STALE_EDGES = 8;
    /** Looks at a screen with nothing to tap before it counts as done, a second apart. */
    private static final int EMPTY_LOOKS = 2;
    private static final long EMPTY_LOOK_DELAY = 1000;
    private static final int MAX_SPLASH_WAITS = 10;
    private static final int MAX_FOREIGN_BACKS = 4;
    /** How long a launched app may take to appear before it counts as gone. */
    private static final long LAUNCH_GRACE = 6000;
    private static final int MAX_RELAUNCHES = 250;
    private static final int MAX_RELAUNCHES_NO_LIMIT = 1000;
    private static final int MAX_FRONTIER_TRIES = 6;  // give up on an unreachable frontier node
    private static final int CLEAR_POLLS_TO_RESUME = 2;
    /** Polls a hidden window must stay in front before it counts as a system prompt. */
    private static final int HIDDEN_POLLS_TO_WAIT = 4;

    // Blind-tap grid for games / canvas / WebView that expose little to tap by name.
    private static final int SPARSE_ELEMENTS = 3;
    private static final int GRID_COLUMNS = 4;
    private static final int GRID_ROWS = 8;
    private static final float GRID_TOP = 0.1f;
    private static final float GRID_BOTTOM = 0.92f;

    // Image fingerprint (difference hash) for the confirm step and duplicate backstop.
    private static final int HASH_WIDTH = 33;
    private static final int HASH_HEIGHT = 32;
    private static final int SAME_IMAGE_BITS = 6;
    private static final float STATUS_BAR_FRACTION = 0.05f;
    private static final int BLANK_LUMA_RANGE = 6;

    private enum Nav { EXPLORE, BACK_SEARCH, RELAUNCHED }

    private static final class Node {
        String key;
        String title;
        String folder;
        final Set<String> actions = new HashSet<>();
        final Set<String> tried = new HashSet<>();
        final Map<String, String> edges = new HashMap<>(); // action signature -> target node key
        final Map<String, String> edgeLabels = new HashMap<>(); // action signature -> what was tapped
        String parentKey;                     // the screen it was first reached from, for the map
        String shot;                          // its screenshot's file name
        int order;                            // discovery order
        boolean captured;
        boolean exhausted;
        boolean listDone;                     // a list row here already led to a known screen
        final Map<String, Integer> listTemplateCounts = new HashMap<>(); // layout -> pages opened from rows
        final Map<String, String> listTemplateNodes = new HashMap<>();   // layout -> first such page
        /** Each element's look-alike set, if it's in one. */
        final Map<String, String> actionGroups = new HashMap<>();
        int taps;
        /** Scrolled to the bottom at least once, so every element on it has been seen. */
        boolean scrolledToEnd;
        /** Elements in lists, which stop counting once one row stands in for the list. */
        final Set<String> listActions = new HashSet<>();
        int gridTaps;
        /** Times this screen was found with nothing to tap, waiting for its content to load. */
        int emptyLooks;
        int captureFails;
        int frontierTries;
        // For the report.
        String via;                           // what was tapped to first reach it
        boolean auth;
        RunReport.Outcome outcome = RunReport.Outcome.NOT_CAPTURED;
        String note;                          // the message behind the outcome, if any
        String sameAs;                        // for a duplicate, the screen it looked like
        String thumb;                         // its thumbnail's file name in the report cache
        String fullShot;                      // its full-length screenshot, if it scrolls
        String clip;                          // the clip of the tap that first opened it
        final List<Shown> shown = new ArrayList<>(); // its tappable elements, as captured
        int shotWidth, shotHeight;
    }

    /** A tappable element on a captured screen, and where it was. */
    private static final class Shown {
        String signature;
        String label;
        String kind;
        Rect bounds;
    }

    private static final class Action {
        String sourceKey;
        String signature;
        String label;
        boolean listItem;
        String group;
    }

    private HandlerThread engineThread;
    private Handler engine;
    private OverlayController overlay;
    private ScreenshotStore store;
    private final Runnable stepRunnable = this::doStep;

    private final Map<String, Node> nodes = new HashMap<>();
    /**
     * Look-alike sets: taps per set and outcome, and sets sampled enough. Shared by every screen
     * of one template, so a calendar or list redrawn as a new screen keeps what was learnt.
     */
    private final Map<String, Integer> groupRepeats = new HashMap<>();
    private final Set<String> groupsDone = new HashSet<>();

    private String launcherPkg = "";
    private String currentActivity = "";
    private volatile long lastEventAt;

    private Node root;
    /** The app's main screen: the first one with a bottom tab bar. */
    private Node home;
    private Node current;
    private Node authNode;
    private final Set<String> skippedAuth = new HashSet<>();
    private Action lastAction;

    private Nav nav = Nav.EXPLORE;
    private int backsLeft;
    private int routeTaps;
    private int splashWaits;

    private long[] lastCapturedImage;
    private int steps;
    private int relaunches;
    /** When the target was last launched, to give it time to show before calling it lost. */
    private long launchedAt;
    private int foreignBacks;
    private long loadingSince;
    /** The screen being visited, and how far down it has been scrolled on this visit. */
    private String visitKey;
    private int visitScrolls;
    private boolean visitAtEnd;
    /** Set by a scroll: the screen scrolled, and what it showed before. */
    private String scrolledFrom;
    private String scrolledText;
    /** Screen states reached by scrolling, mapped to the screen they belong to. */
    private final Map<String, String> aliases = new HashMap<>();
    /** The user chose to carry on without a connection; cleared once it's back. */
    private boolean offlineAccepted;
    private long runStartedAt;
    private String lastShotKey;
    private final Map<String, Integer> errorRetries = new HashMap<>();
    /** Frames of the last tap, until it's known whether it opened a new screen. */
    private List<Bitmap> pendingClip;
    private long[] pendingClipTimes;
    private String clipNode;
    private int clearPolls;
    private int hiddenPolls;
    private int grantedBeforePrompt;
    private boolean seenTarget;

    // ---- Lifecycle ----------------------------------------------------------

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        engineThread = new HandlerThread("engine");
        engineThread.start();
        engine = new Handler(engineThread.getLooper());
        overlay = new OverlayController(this);
        ResolveInfo home = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY);
        if (home != null && home.activityInfo != null) launcherPkg = home.activityInfo.packageName;
        Crawler.notifyChanged();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        int type = event.getEventType();
        CharSequence pkg = event.getPackageName();
        if (pkg != null && Crawler.targetPackage.contentEquals(pkg)
                && (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
            lastEventAt = SystemClock.uptimeMillis();
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence cls = event.getClassName();
        if (pkg == null || cls == null || !Crawler.targetPackage.contentEquals(pkg)) return;
        String name = cls.toString();
        if (name.startsWith("android.")) return;
        currentActivity = name.substring(name.lastIndexOf('.') + 1)
                .replace("Activity", "").replace("Fragment", "");
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        if (Crawler.isActive()) {
            Crawler.state = Crawler.State.IDLE;
            Crawler.status("Accessibility service stopped.");
        }
        Crawler.notifyChanged();
        if (overlay != null) overlay.detach();
        if (store != null) store.close();
        if (engineThread != null) engineThread.quitSafely();
        super.onDestroy();
    }

    // ---- Controls -----------------------------------------------------------

    public void startCrawl() { startCrawl(false); }

    /**
     * Starts a run. {@code resume} picks up the last stopped run of this app where it left off;
     * with {@link Crawler#fromHere} set, the run waits for you to open the screen to start from.
     */
    public void startCrawl(boolean resume) {
        overlay.attach();
        engine.post(() -> {
            if (store != null) store.close();
            store = new ScreenshotStore(this, Crawler.targetLabel, resume);
            beginRun(resume);
        });
    }

    public void togglePause() {
        engine.post(() -> {
            switch (Crawler.state) {
                case RUNNING:
                    engine.removeCallbacks(stepRunnable);
                    Crawler.state = Crawler.State.PAUSED;
                    Crawler.status(getString(R.string.status_paused));
                    break;
                case PAUSED:
                    resumeRunning(getString(R.string.status_resuming));
                    break;
                case WAITING_AUTH:
                    if (authNode != null) skippedAuth.add(authNode.key);
                    resumeRunning(getString(R.string.status_auth_skipped));
                    break;
                case WAITING_PERMISSION:
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    break;
                case WAITING_NETWORK:
                    offlineAccepted = true;
                    resumeRunning(getString(R.string.status_network_skipped));
                    break;
                default:
                    break;
            }
        });
    }

    public void restartCrawl() {
        engine.post(() -> {
            if (!Crawler.isActive()) return;
            engine.removeCallbacks(stepRunnable);
            store.deleteRunShots();
            deleteSavedRun(this, Crawler.targetPackage);
            beginRun(false);
        });
    }

    public void stopCrawl() {
        engine.post(() -> finish(getString(R.string.summary_stopped)));
    }

    private void beginRun(boolean resume) {
        Crawler.resetCounters();
        Crawler.lastReportUri = null;
        Crawler.lastReportPath = null;
        nodes.clear();
        skippedAuth.clear();
        groupRepeats.clear();
        groupsDone.clear();
        currentActivity = "";
        root = null;
        home = null;
        current = null;
        authNode = null;
        lastAction = null;
        nav = Nav.EXPLORE;
        routeTaps = 0;
        backsLeft = 0;
        lastCapturedImage = null;
        steps = 0;
        relaunches = 0;
        foreignBacks = 0;
        loadingSince = 0;
        visitKey = null;
        scrolledFrom = null;
        aliases.clear();
        offlineAccepted = false;
        runStartedAt = System.currentTimeMillis();
        lastShotKey = null;
        errorRetries.clear();
        hiddenPolls = 0;
        seenTarget = false;
        if (resume && !loadRun()) resume = false;
        if (!resume) deleteSavedRun(this, Crawler.targetPackage);
        if (Crawler.fromHere && !resume) {
            // Wait, paused, while you open the screen to start from; ▶ starts the run there.
            Crawler.state = Crawler.State.PAUSED;
            if (launchTarget()) Crawler.status(getString(R.string.status_from_here));
            else finish(getString(R.string.summary_launch_failed));
            return;
        }
        Crawler.state = Crawler.State.RUNNING;
        if (resume) nav = Nav.RELAUNCHED;
        if (launchTarget(true)) {
            Crawler.status(getString(R.string.status_exploring));
            engine.postDelayed(stepRunnable, FIRST_STEP_DELAY);
        } else {
            finish(getString(R.string.summary_launch_failed));
        }
    }

    private boolean launchTarget() { return launchTarget(false); }

    /** {@code fromStart} reopens the app at its start screen; otherwise it comes back as it was. */
    private boolean launchTarget(boolean fromStart) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(Crawler.targetPackage);
        if (launch == null) return false;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // A run opens the app at its start, not on whatever screen it was last left, since an
        // earlier run or the user may have left it deep inside. Relaunches bring it back as it
        // was: restarting an app that is slow to start would only make it slower.
        if (fromStart) launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(launch);
        launchedAt = SystemClock.uptimeMillis();
        return true;
    }

    private void resumeRunning(String status) {
        Crawler.state = Crawler.State.RUNNING;
        Crawler.status(status);
        reschedule(STEP_DELAY);
    }

    private void finish(String why) {
        if (!Crawler.isActive()) return;
        engine.removeCallbacks(stepRunnable);
        Crawler.state = Crawler.State.IDLE;
        discardClip();
        Crawler.lastSummary = getString(R.string.summary_format, why, Crawler.shotCount,
                Crawler.folderCount, Crawler.duplicatesSkipped, Crawler.permissionsGranted);
        Crawler.status(why);
        if (frontier() != null && !nodes.isEmpty()) saveRun();
        else deleteSavedRun(this, Crawler.targetPackage);
        if (store != null && !nodes.isEmpty()) {
            store.saveMap(appMap());
            store.saveReport(report(why));
        }
        overlay.detach();
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private void reschedule(long delay) {
        if (Crawler.isActive()) engine.postDelayed(stepRunnable, delay);
    }

    // ---- Step loop ----------------------------------------------------------

    private void doStep() {
        Crawler.State state = Crawler.state;
        if (state == Crawler.State.IDLE || state == Crawler.State.PAUSED) return;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            String pkg = pkgOf(root);
            if (state != Crawler.State.RUNNING) { stepWaiting(state, root, pkg); return; }

            if (Crawler.shotCount >= Crawler.maxShots) { finish(getString(R.string.summary_limit)); return; }
            if (++steps > MAX_STEPS) { finish(doneMessage()); return; }
            if (isOnline()) {
                offlineAccepted = false;
            } else if (!offlineAccepted) {
                enterNetworkWait();
                return;
            }
            if (root == null) { onNoRoot(); return; }
            hiddenPolls = 0;

            if (pkg.equals(getPackageName()) || (pkg.equals(SYSTEM_UI) && !isBiometricPrompt(root))) {
                reschedule(LOADING_POLL_DELAY);
            } else if (isPermissionDialog(pkg)) {
                enterPermissionWait();
            } else if ((isExternalAuth(pkg) && looksLikeSignIn(root)) || pkg.equals(SYSTEM_UI)) {
                enterAuthWait(null);
            } else if (pkg.equals(launcherPkg) || pkg.isEmpty()) {
                // A relaunched app may take a few seconds to show; don't relaunch it again sooner.
                boolean starting = SystemClock.uptimeMillis() - launchedAt < LAUNCH_GRACE;
                if (seenTarget && !starting) onLost(); else reschedule(LOADING_POLL_DELAY);
            } else if (pkg.equals(ANDROID) && isNotResponding(root)) {
                waitForApp(root);
            } else if (!pkg.equals(Crawler.targetPackage)) {
                onForeign();
            } else {
                seenTarget = true;
                foreignBacks = 0;
                onTarget();
            }
        } catch (RuntimeException e) {
            Crawler.status("Step error: " + e.getClass().getSimpleName());
            reschedule(LOADING_POLL_DELAY);
        }
    }

    /**
     * No readable window in front. Since Android 14, system permission prompts are hidden from
     * accessibility services that aren't assistive tools: the window is there and focused, but
     * its contents aren't. Once one has stayed up for a moment, wait for the user to answer it.
     */
    private void onNoRoot() {
        if (seenTarget && hiddenAppWindowInFront()) {
            if (++hiddenPolls >= HIDDEN_POLLS_TO_WAIT) {
                hiddenPolls = 0;
                enterPermissionWait();
                return;
            }
        } else {
            hiddenPolls = 0;
        }
        reschedule(LOADING_POLL_DELAY);
    }

    private boolean hiddenAppWindowInFront() {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) return false;
        for (AccessibilityWindowInfo w : windows) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            if (!w.isActive() && !w.isFocused()) continue;
            if (w.getRoot() == null) return true;
        }
        return false;
    }

    /** On the target app: settle, identify the node, capture it, then act. */
    private void onTarget() {
        boolean settled = settleOnTarget();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !pkgOf(root).equals(Crawler.targetPackage)) {
            reschedule(LOADING_POLL_DELAY);
            return;
        }
        ScreenAnalyzer.Result a = analyze(root);
        Node known = lookup(a.pageKey);
        if (Crawler.fromHere && this.root != null && known == null && lastAction == null && scrolledFrom == null) {
            // Back led above the starting screen.
            finish(fromHereEnd());
            return;
        }
        boolean fresh = known == null || !known.captured;
        if (a.loading) {
            // Content coming over the network: give it time to arrive before capturing.
            long now = SystemClock.uptimeMillis();
            if (loadingSince == 0) loadingSince = now;
            if (now - loadingSince < (fresh ? MAX_LOAD_WAIT : MAX_LOAD_WAIT_KNOWN)) {
                if (fresh) Crawler.status(getString(R.string.status_loading));
                reschedule(LOADING_POLL_DELAY);
                return;
            }
        }
        loadingSince = 0;
        if (a.networkError && fresh && retryFailedLoad(a)) return;

        Node node = resolveNode(a);
        current = node;

        if (a.auth && !skippedAuth.contains(node.key)) {
            if (!node.captured) node.captured = captureStable(node, a);
            enterAuthWait(node);
            return;
        }

        if (!node.captured) {
            node.captured = captureStable(node, a);
            keepClip(node);
            if (node.shot != null && Crawler.fullPage && captureFullPage(node, a)) {
                reschedule(STEP_DELAY);           // scrolled and back: look again before tapping
                return;
            }
        }

        chooseAndAct(node, a);
    }

    /**
     * Saves the whole of a scrolling page as one tall image next to its screenshot, then scrolls
     * back to the top. Returns true if it scrolled.
     */
    private boolean captureFullPage(Node node, ScreenAnalyzer.Result a) {
        ScreenCaptureService capture = ScreenCaptureService.instance;
        AccessibilityNodeInfo area = a.scrollable;
        if (capture == null || area == null || a.scrollBounds == null) return false;
        if (a.scrollBounds.height() < getResources().getDisplayMetrics().heightPixels / 4) return false;
        long hiddenAt = overlay.hideForCapture();
        int scrolls = 0;
        PageStitcher stitcher = null;
        try {
            Bitmap first = capture.captureFrameAfter(hiddenAt + HIDE_FRAME_GAP);
            if (first == null) return false;
            stitcher = new PageStitcher(first, a.scrollBounds, navBarOverlap(a.scrollBounds, first.getHeight()));
            while (scrolls < MAX_FULL_PAGE_SCROLLS && !stitcher.full()
                    && Crawler.state == Crawler.State.RUNNING) {
                area.refresh();
                if (!area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
                scrolls++;
                long scrolledAt = SystemClock.uptimeMillis();
                SystemClock.sleep(FULL_PAGE_SETTLE);
                capture.awaitQuietScreen(PIXEL_QUIET, PIXEL_MAX_WAIT);
                Bitmap frame = capture.captureFrameAfter(scrolledAt);
                if (frame == null) break;
                if (stitcher.add(frame) <= 0) { frame.recycle(); break; }
            }
            if (stitcher.grew()) {
                Bitmap page = stitcher.compose();
                stitcher = null;
                node.fullShot = store.saveFullPage(page, node.folder, node.shot);
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            // A page too big to join is left with its ordinary screenshot.
        } finally {
            if (stitcher != null) stitcher.discard();
            for (int i = 0; i <= scrolls; i++) {
                area.refresh();
                if (!area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) break;
                SystemClock.sleep(SCROLL_BACK_PAUSE);
            }
            overlay.showAfterCapture();
        }
        return scrolls > 0;
    }

    /** Taps the page's Retry button once, in case the failure was a passing one. */
    private boolean retryFailedLoad(ScreenAnalyzer.Result a) {
        int tries = errorRetries.getOrDefault(a.pageKey, 0);
        if (tries >= MAX_ERROR_RETRIES) return false;
        for (ScreenAnalyzer.Candidate c : a.candidates) {
            if (c.label == null || !RETRY.matcher(c.label.toLowerCase(java.util.Locale.ROOT)).matches()) continue;
            errorRetries.put(a.pageKey, tries + 1);
            Crawler.status(getString(R.string.status_retrying));
            tapCandidate(c);
            reschedule(AFTER_RETRY_DELAY);
            return true;
        }
        return false;
    }

    private Node lookup(String pageKey) {
        Node n = nodes.get(pageKey);
        if (n != null) return n;
        String owner = aliases.get(pageKey);
        return owner == null ? null : nodes.get(owner);
    }

    /** Find or create the node for this screen, and record the edge that reached it. */
    private Node resolveNode(ScreenAnalyzer.Result a) {
        Node source = lastAction != null ? nodes.get(lastAction.sourceKey) : null;
        Node node = lookup(a.pageKey);
        if (scrolledFrom != null) {
            // Scrolling changes what's on screen, not which screen it is.
            Node owner = nodes.get(scrolledFrom);
            if (owner != null && node != owner) {
                if (node == null || !node.captured) aliases.put(a.pageKey, owner.key);
                node = owner;
            }
        }
        if (node == null && source != null && lastAction.listItem) node = sameTemplateFromList(source, a);
        boolean isNew = node == null;
        if (isNew) {
            node = new Node();
            node.key = a.pageKey;
            // Single-activity apps (Flutter, Compose) share one activity name, so a screen with no
            // visible title is better named by what was tapped to open it.
            node.title = firstNonEmpty(a.title, lastAction != null ? lastAction.label : null,
                    a.activity, FOLDER_DEFAULT);
            if (root == null && !a.auth) root = node;
            node.folder = folderFor(a, source);
            node.order = nodes.size();
            node.auth = a.auth;
            if (pendingClip != null && lastAction != null) clipNode = node.key;
            if (source != null && lastAction != null) {
                node.parentKey = source.key;
                node.via = lastAction.label;
            }
            if (home == null && !a.auth && !Crawler.fromHere && hasBottomTabs(a)) {
                // The tabbed main screen heads its own tree, rather than sitting under the
                // onboarding screens that led to it the first time.
                home = node;
                node.folder = FOLDER_HOME;
                node.parentKey = null;
                node.via = null;
            }
            nodes.put(node.key, node);
            if (source != null && lastAction.listItem) {
                source.listTemplateCounts.merge(a.structuralKey, 1, Integer::sum);
                source.listTemplateNodes.putIfAbsent(a.structuralKey, node.key);
            }
        }
        if (source != null && lastAction != null) {
            source.edges.put(lastAction.signature, node.key);
            source.edgeLabels.put(lastAction.signature, lastAction.label);
            // A row opening the same page another row of this list opened: it's a feed of items.
            // Rows that change the screen in place (switches, chips) or open other known
            // screens (a settings menu) don't count.
            if (lastAction.listItem && !isNew && node != source
                    && source.listTemplateNodes.containsValue(node.key)) {
                source.listDone = true;
            }
            // A few of a set opening the same kind of page: the rest of the set would too, so
            // they're skipped. Pages are compared by template, so two licence pages or two days of
            // a calendar count as the same kind of page however much text or which day they show.
            // Items that act in place, like the rows of a settings menu, each do something of their
            // own, so they are all tried.
            if (lastAction.group != null && !Crawler.everyItem && node != source) {
                String outcome = lastAction.group + "|" + a.templateKey;
                if (groupRepeats.merge(outcome, 1, Integer::sum) >= SAMPLE_REPEATS) {
                    groupsDone.add(lastAction.group);
                }
            }
        }
        lastAction = null;
        // Don't re-toggle the tab we're already on.
        for (ScreenAnalyzer.Candidate c : a.candidates) {
            if (c.selected) node.tried.add(c.signature);
        }
        return node;
    }

    /**
     * Once a list's rows have opened {@link #MAX_SAME_TEMPLATE_PAGES} pages sharing one layout,
     * it's a feed of items: further rows map to the first of those pages instead of new ones.
     */
    private Node sameTemplateFromList(Node source, ScreenAnalyzer.Result a) {
        Integer count = source.listTemplateCounts.get(a.structuralKey);
        if (count == null || count < MAX_SAME_TEMPLATE_PAGES) return null;
        String first = source.listTemplateNodes.get(a.structuralKey);
        return first == null ? null : nodes.get(first);
    }

    private String folderFor(ScreenAnalyzer.Result a, Node source) {
        if (a.auth) return FOLDER_SIGN_IN;
        if (source == null) {
            if (Crawler.fromHere) return firstNonEmpty(a.title, FOLDER_START);
            if (home != null) return FOLDER_HOME;
            return hasBottomTabs(a) ? FOLDER_HOME : FOLDER_START;
        }
        String name = firstNonEmpty(lastAction != null ? lastAction.label : null,
                a.title, a.activity, FOLDER_DEFAULT);
        return nest(source.folder, name);
    }

    private static boolean hasBottomTabs(ScreenAnalyzer.Result a) {
        int tabs = 0;
        for (ScreenAnalyzer.Candidate c : a.candidates) if (c.bottomBar) tabs++;
        return tabs >= 2;
    }

    private void chooseAndAct(Node node, ScreenAnalyzer.Result a) {
        // Record the elements this screen exposes.
        for (ScreenAnalyzer.Candidate c : a.candidates) {
            node.actions.add(c.signature);
            if (c.listItem) node.listActions.add(c.signature);
            if (c.group != null) node.actionGroups.put(c.signature, c.group);
        }
        if (!node.key.equals(visitKey)) {
            visitKey = node.key;
            visitScrolls = 0;
            visitAtEnd = false;
        }
        if (node.key.equals(scrolledFrom) && scrolledText != null
                && scrolledText.equals(TextUtils.join("\n", a.text))) {
            visitAtEnd = true;                    // the last scroll moved nothing: this is the bottom
            node.scrolledToEnd = true;
        }
        scrolledFrom = null;

        // Work left here, wherever navigation was heading: do it.
        ScreenAnalyzer.Candidate next = untriedCandidate(node, a);
        if (next != null) {
            nav = Nav.EXPLORE;
            routeTaps = 0;
            execute(node, next);
            reschedule(STEP_DELAY);
            return;
        }

        // Further down the page: on a first visit everything is new; later, only if elements seen
        // down there are still untried.
        if (!visitAtEnd && visitScrolls < MAX_SCROLLS_PER_VISIT
                && (!node.scrolledToEnd || untriedOffscreen(node, a)) && scroll(node, a)) {
            reschedule(STEP_DELAY);
            return;
        }

        // Blind taps only help where the screen is drawn (games, web, video) or says next to nothing.
        boolean opaque = a.drawnContent || a.text.size() < SPARSE_ELEMENTS;
        if (opaque && a.candidates.size() < SPARSE_ELEMENTS && node.gridTaps < GRID_COLUMNS * GRID_ROWS) {
            gridTap(node);
            reschedule(STEP_DELAY);
            return;
        }

        // Nothing to tap may only mean the content hasn't arrived yet, like a list that loads
        // after its page opens: look again before calling the screen done.
        if (a.candidates.isEmpty() && node.emptyLooks < EMPTY_LOOKS) {
            node.emptyLooks++;
            reschedule(EMPTY_LOOK_DELAY);
            return;
        }

        node.exhausted = true;
        goToFrontier(node, a);
    }

    /** The next element worth tapping here, skipping dead ends and repeated list rows. */
    private ScreenAnalyzer.Candidate untriedCandidate(Node node, ScreenAnalyzer.Result a) {
        if (node.taps >= MAX_TAPS_PER_NODE) return null;
        for (ScreenAnalyzer.Candidate c : a.candidates) {        // already priority-sorted
            if (node.tried.contains(c.signature)) continue;
            if (c.listItem && node.listDone) continue;            // one row stands in for the list
            if (c.group != null && groupsDone.contains(c.group)) continue;   // a few stand in for the set
            String target = node.edges.get(c.signature);
            if (target != null) {
                Node tn = nodes.get(target);
                if (tn != null && tn.exhausted && tn.captured) { node.tried.add(c.signature); continue; }
            }
            return c;
        }
        return null;
    }

    private void execute(Node node, ScreenAnalyzer.Candidate c) {
        node.tried.add(c.signature);
        node.taps++;
        lastAction = new Action();
        lastAction.sourceKey = node.key;
        lastAction.signature = c.signature;
        lastAction.label = c.label;
        lastAction.listItem = c.listItem;
        lastAction.group = c.group;
        scrolledFrom = null;
        if (Crawler.recordClips && !c.editable) recordTap(c);
        else tapCandidate(c);
    }

    /**
     * Taps while filming: a frame before the tap, then the screen for a moment after it. The
     * frames are kept until it's known whether the tap opened a new screen.
     */
    private void recordTap(ScreenAnalyzer.Candidate c) {
        discardClip();
        ScreenCaptureService capture = ScreenCaptureService.instance;
        if (capture == null) { tapCandidate(c); return; }
        List<Bitmap> frames = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        long hiddenAt = overlay.hideForCapture();
        try {
            // The first frame after hiding can still be on its way with the panel in it.
            Bitmap before = capture.captureFrameAfter(hiddenAt + HIDE_FRAME_GAP);
            long t0 = SystemClock.uptimeMillis();
            if (before != null) { frames.add(clipFrame(before)); times.add(0L); }
            tapCandidate(c);
            while (SystemClock.uptimeMillis() - t0 < CLIP_LENGTH && frames.size() < MAX_CLIP_FRAMES) {
                SystemClock.sleep(CLIP_FRAME_GAP);
                Bitmap f = capture.captureFrameAfter(SystemClock.uptimeMillis() - CLIP_FRAME_GAP);
                if (f == null) continue;
                frames.add(clipFrame(f));
                times.add(SystemClock.uptimeMillis() - t0);
            }
        } catch (OutOfMemoryError e) {
            for (Bitmap b : frames) b.recycle();
            frames.clear();
        } finally {
            overlay.showAfterCapture();
        }
        if (frames.size() < 2) { for (Bitmap b : frames) b.recycle(); return; }
        pendingClip = frames;
        pendingClipTimes = new long[times.size()];
        for (int i = 0; i < times.size(); i++) pendingClipTimes[i] = times.get(i);
    }

    /** Why a run from a screen ended: all of it explored, or the way back to the rest lost. */
    private String fromHereEnd() {
        return getString(frontier() == null ? R.string.summary_from_here_done : R.string.summary_from_here_left);
    }

    /**
     * Why the run ended when nothing more can be done now: all of it explored, or the app kept
     * leaving or could not be brought back, with screens still to explore.
     */
    private String doneMessage() {
        if (frontier() != null) return getString(R.string.summary_stuck);
        return getString(Crawler.fromHere ? R.string.summary_from_here_done : R.string.summary_complete);
    }

    /** How far the system navigation bar reaches up into this area, in pixels. */
    private int navBarOverlap(Rect area, int screenHeight) {
        int top = screenHeight;
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows != null) {
            Rect r = new Rect();
            for (AccessibilityWindowInfo w : windows) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) continue;
                w.getBoundsInScreen(r);
                // A bar along the bottom edge: the navigation bar or gesture handle.
                if (r.bottom >= screenHeight && r.top > screenHeight / 2 && r.width() > r.height()) {
                    top = Math.min(top, r.top);
                }
            }
        }
        if (top == screenHeight) {
            int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (id != 0) top = screenHeight - getResources().getDimensionPixelSize(id);
        }
        return Math.max(0, area.bottom - top);
    }

    private static Bitmap clipFrame(Bitmap full) {
        int w = CLIP_WIDTH, h = (Math.round(full.getHeight() * CLIP_WIDTH / (float) full.getWidth())) & ~1;
        Bitmap small = Bitmap.createScaledBitmap(full, w, h, true);
        if (small != full) full.recycle();
        return small;
    }

    private void discardClip() {
        if (pendingClip != null) for (Bitmap b : pendingClip) b.recycle();
        pendingClip = null;
        clipNode = null;
    }

    /** Saves the clip of the tap that opened this screen, now it has a screenshot to sit beside. */
    private void keepClip(Node node) {
        if (pendingClip == null) return;
        if (node.key.equals(clipNode) && node.shot != null) {
            node.clip = store.saveClip(pendingClip, pendingClipTimes, node.folder, node.shot);
            pendingClip = null;
            clipNode = null;
        } else {
            discardClip();
        }
    }

    private void tapCandidate(ScreenAnalyzer.Candidate c) {
        if (c.editable) {
            // A value that suits the field, so the form accepts it; secrets are left empty.
            String value = FormFiller.valueFor(c.node, c.label);
            if (value == null) return;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
            if (c.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return;
        }
        AccessibilityNodeInfo clickable = c.node;
        while (clickable != null && !clickable.isClickable()) clickable = clickable.getParent();
        if (clickable == null || !clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            Rect r = new Rect();
            c.node.getBoundsInScreen(r);
            tapAt(r.centerX(), r.centerY());
        }
    }

    private boolean scroll(Node node, ScreenAnalyzer.Result a) {
        if (a.scrollable == null) return false;
        if (!a.scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            visitAtEnd = true;
            node.scrolledToEnd = true;
            return false;
        }
        visitScrolls++;
        scrolledFrom = node.key;
        scrolledText = TextUtils.join("\n", a.text);
        lastAction = null;    // a scroll is not a graph edge
        return true;
    }

    /** True for an element of a look-alike set that enough of its set already stand in for. */
    private boolean sampledEnough(Node n, String sig) {
        String group = n.actionGroups.get(sig);
        return group != null && groupsDone.contains(group);
    }

    /** Elements seen further down this screen on an earlier visit that haven't been tapped. */
    private boolean untriedOffscreen(Node node, ScreenAnalyzer.Result a) {
        Set<String> visible = new HashSet<>();
        for (ScreenAnalyzer.Candidate c : a.candidates) visible.add(c.signature);
        for (String sig : node.actions) {
            if (node.tried.contains(sig) || visible.contains(sig)) continue;
            if (node.listDone && node.listActions.contains(sig)) continue;
            if (sampledEnough(node, sig)) continue;
            return true;
        }
        return false;
    }

    private void gridTap(Node node) {
        int index = node.gridTaps++;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float cellWidth = dm.widthPixels / (float) GRID_COLUMNS;
        float top = dm.heightPixels * GRID_TOP;
        float cellHeight = dm.heightPixels * (GRID_BOTTOM - GRID_TOP) / GRID_ROWS;
        lastAction = null;
        tapAt(cellWidth * (index % GRID_COLUMNS + 0.5f),
                top + cellHeight * (index / GRID_COLUMNS + 0.5f));
    }

    private void tapAt(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 50))
                .build(), null, null);
    }

    // ---- Navigation to the next unexplored screen ---------------------------

    /** Heads for the nearest screen with work left: along known edges, else Back, else relaunch. */
    private void goToFrontier(Node from, ScreenAnalyzer.Result a) {
        if (frontier() == null) { finish(doneMessage()); return; }

        for (int stale = 0; stale < MAX_STALE_EDGES; stale++) {
            Route route = nearestUnfinished(from);
            if (route == null) break;
            if (++routeTaps > MAX_ROUTE_TAPS) {
                // Edges keep leading somewhere else: stop chasing this screen.
                route.target.frontierTries++;
                if (route.target.frontierTries > MAX_FRONTIER_TRIES) route.target.exhausted = true;
                routeTaps = 0;
                break;
            }
            ScreenAnalyzer.Candidate step = findBySignature(a, route.firstStep);
            if (step != null) {
                nav = Nav.EXPLORE;
                execute(from, step);
                reschedule(STEP_DELAY);
                return;
            }
            from.edges.remove(route.firstStep);           // the element is gone: forget that edge
        }

        if (nav == Nav.RELAUNCHED && a.candidates.isEmpty() && ++splashWaits <= MAX_SPLASH_WAITS) {
            reschedule(WAIT_POLL_DELAY);                  // still on a splash screen
            return;
        }
        if (nav == Nav.RELAUNCHED) {
            // Freshly opened and no known way on: what's left can't be reached from the start.
            giveUpUnreachable(from);
            if (frontier() == null) { finish(doneMessage()); return; }
        }
        if (nav != Nav.BACK_SEARCH) { nav = Nav.BACK_SEARCH; backsLeft = MAX_BACKS_SEARCH; }
        if (backsLeft > 0) {
            backsLeft--;
            performGlobalAction(GLOBAL_ACTION_BACK);     // cheap retreat; may land on work to do
            reschedule(AFTER_BACK_DELAY);
        } else {
            relaunch();
        }
    }

    private static final class Route {
        Node target;
        String firstStep;
    }

    /** Breadth-first over known edges: the closest unfinished screen and the first tap toward it. */
    private Route nearestUnfinished(Node from) {
        Map<String, String> firstStep = new HashMap<>();   // node key -> first edge from `from`
        java.util.ArrayDeque<Node> queue = new java.util.ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        seen.add(from.key);
        queue.add(from);
        while (!queue.isEmpty()) {
            Node n = queue.poll();
            for (Map.Entry<String, String> e : n.edges.entrySet()) {
                Node t = nodes.get(e.getValue());
                if (t == null || !seen.add(t.key)) continue;
                String first = n == from ? e.getKey() : firstStep.get(n.key);
                firstStep.put(t.key, first);
                if (isUnfinished(t)) {
                    Route r = new Route();
                    r.target = t;
                    r.firstStep = first;
                    return r;
                }
                queue.add(t);
            }
        }
        return null;
    }

    /** Marks unfinished screens with no known route from here as done: nothing more can be done. */
    private void giveUpUnreachable(Node from) {
        for (Node n : nodes.values()) {
            if (n != from && isUnfinished(n)) {
                n.frontierTries++;
                if (n.frontierTries > MAX_FRONTIER_TRIES) n.exhausted = true;
            }
        }
    }

    private boolean isUnfinished(Node n) {
        if (n.exhausted) return false;
        if (n.frontierTries > MAX_FRONTIER_TRIES) { n.exhausted = true; return false; }
        for (String sig : n.actions) {
            if (n.tried.contains(sig)) continue;
            if (n.listDone && n.listActions.contains(sig)) continue;   // a row stands in for the list
            if (sampledEnough(n, sig)) continue;
            return true;
        }
        return false;
    }

    /** Any screen with work left, or null when the whole reachable app is done. */
    private Node frontier() {
        Node best = null;
        for (Node n : nodes.values()) {
            if (isUnfinished(n) && (best == null || n.order < best.order)) best = n;
        }
        return best;
    }

    private void relaunch() {
        if (Crawler.fromHere) {
            // Reopening the app would leave the part being explored.
            finish(fromHereEnd());
            return;
        }
        if (++relaunches > (Crawler.noLimit ? MAX_RELAUNCHES_NO_LIMIT : MAX_RELAUNCHES) || !launchTarget()) {
            finish(doneMessage());
            return;
        }
        nav = Nav.RELAUNCHED;
        splashWaits = 0;
        lastAction = null;
        Crawler.status(getString(R.string.status_exploring));
        reschedule(FIRST_STEP_DELAY);
    }

    private static ScreenAnalyzer.Candidate findBySignature(ScreenAnalyzer.Result a, String signature) {
        for (ScreenAnalyzer.Candidate c : a.candidates) {
            if (c.signature.equals(signature)) return c;
        }
        return null;
    }

    private void onForeign() {
        if (++foreignBacks > MAX_FOREIGN_BACKS) { onLost(); return; }
        performGlobalAction(GLOBAL_ACTION_BACK);
        reschedule(AFTER_BACK_DELAY);
    }

    private void onLost() {
        if (frontier() == null) finish(doneMessage());
        else relaunch();
    }

    // ---- Waiting on the user ------------------------------------------------

    private void enterAuthWait(Node node) {
        authNode = node;
        clearPolls = 0;
        Crawler.state = Crawler.State.WAITING_AUTH;
        Crawler.status(getString(R.string.status_auth_wait));
        reschedule(WAIT_POLL_DELAY);
    }

    private void enterPermissionWait() {
        grantedBeforePrompt = grantedPermissionCount();
        Crawler.state = Crawler.State.WAITING_PERMISSION;
        Crawler.status(getString(R.string.status_permission_wait));
        reschedule(WAIT_POLL_DELAY);
    }

    private void stepWaiting(Crawler.State state, AccessibilityNodeInfo root, String pkg) {
        if (state == Crawler.State.WAITING_NETWORK) {
            if (isOnline()) {
                resumeRunning(getString(R.string.status_network_back));
                return;
            }
        } else if (state == Crawler.State.WAITING_PERMISSION) {
            if (root != null && !isPermissionDialog(pkg)) {
                int gained = grantedPermissionCount() - grantedBeforePrompt;
                if (gained > 0) Crawler.permissionsGranted += gained;
                resumeRunning(getString(gained > 0
                        ? R.string.status_permission_granted : R.string.status_permission_declined));
                return;
            }
        } else if (root != null && pkg.equals(Crawler.targetPackage)) {
            clearPolls = analyze(root).auth ? 0 : clearPolls + 1;
            if (clearPolls >= CLEAR_POLLS_TO_RESUME) {
                resumeRunning(getString(R.string.status_auth_done));
                return;
            }
        }
        reschedule(WAIT_POLL_DELAY);
    }

    private static boolean isPermissionDialog(String pkg) {
        return pkg.contains("permissioncontroller") || pkg.contains("packageinstaller");
    }

    private static boolean isExternalAuth(String pkg) {
        return pkg.startsWith("com.google.android.gms") || pkg.contains("credentialmanager");
    }

    /**
     * Play services also shows help pages, feedback forms and licences; only an account picker
     * or sign-in form is worth waiting on. Anything else is left with Back like any other app.
     */
    private boolean looksLikeSignIn(AccessibilityNodeInfo root) {
        if (pkgOf(root).contains("credentialmanager")) return true;
        ScreenAnalyzer.Result a = analyze(root);
        if (a.auth) return true;
        for (String line : a.text) {
            if (ACCOUNT_PROMPT.matcher(line.toLowerCase(java.util.Locale.ROOT)).find()) return true;
        }
        return false;
    }

    /** Android's "isn't responding" dialog, found by its button ids so any language works. */
    private static boolean isNotResponding(AccessibilityNodeInfo root) {
        return !root.findAccessibilityNodeInfosByViewId(ANDROID + ":id/aerr_wait").isEmpty();
    }

    /** The app is busy, often from being opened again and again: give it time, don't close it. */
    private void waitForApp(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> wait = root.findAccessibilityNodeInfosByViewId(ANDROID + ":id/aerr_wait");
        if (!wait.isEmpty()) wait.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
        launchedAt = SystemClock.uptimeMillis();
        reschedule(LOADING_POLL_DELAY);
    }

    private static boolean isBiometricPrompt(AccessibilityNodeInfo root) {
        return !root.findAccessibilityNodeInfosByViewId(SYSTEM_UI + ":id/biometric_icon").isEmpty()
                || !root.findAccessibilityNodeInfosByViewId(SYSTEM_UI + ":id/biometric_scrollview").isEmpty();
    }

    private int grantedPermissionCount() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(
                    Crawler.targetPackage, PackageManager.GET_PERMISSIONS);
            if (info.requestedPermissionsFlags == null) return 0;
            int granted = 0;
            for (int flags : info.requestedPermissionsFlags) {
                if ((flags & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0) granted++;
            }
            return granted;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    // ---- Settle gate --------------------------------------------------------

    /**
     * Blocks until the screen has stopped changing: accessibility events quiet for
     * {@link #EVENT_DEBOUNCE}, the structural hash stable across {@link #TREE_STABLE_POLLS}
     * polls, no progress spinner, and finally the pixels quiet. Returns false if it never
     * settled within {@link #MAX_SETTLE} (constant animation/video) or the window changed.
     */
    private boolean settleOnTarget() {
        long deadline = SystemClock.uptimeMillis() + MAX_SETTLE;
        String lastKey = null;
        int stable = 0;
        while (SystemClock.uptimeMillis() < deadline && Crawler.state == Crawler.State.RUNNING) {
            if (SystemClock.uptimeMillis() - lastEventAt < EVENT_DEBOUNCE) {
                SystemClock.sleep(SETTLE_POLL);
                continue;
            }
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r == null) { SystemClock.sleep(SETTLE_POLL); continue; }
            if (!pkgOf(r).equals(Crawler.targetPackage)) return false;
            ScreenAnalyzer.Result a = analyze(r);
            if (a.loading) { SystemClock.sleep(SETTLE_POLL); continue; }
            if (a.structuralKey.equals(lastKey)) stable++;
            else { lastKey = a.structuralKey; stable = 0; }
            if (stable >= TREE_STABLE_POLLS) {
                ScreenCaptureService c = ScreenCaptureService.instance;
                if (c != null) c.awaitQuietScreen(PIXEL_QUIET, PIXEL_MAX_WAIT);
                return true;
            }
            SystemClock.sleep(SETTLE_POLL);
        }
        return false;
    }

    // ---- Capture ------------------------------------------------------------

    /**
     * Saves one screenshot of this node, plus a text file of its on-screen text. Confirms the
     * screen is static with two frames taken {@link #CONFIRM_DELAY} apart so a mid-transition
     * frame is never saved. Returns true once the node is captured (or is blank/secure and
     * should stop being retried).
     */
    private boolean captureStable(Node node, ScreenAnalyzer.Result a) {
        ScreenCaptureService capture = ScreenCaptureService.instance;
        if (capture == null) {
            engine.removeCallbacks(stepRunnable);
            Crawler.state = Crawler.State.PAUSED;
            Crawler.status(getString(R.string.status_capture_lost));
            return false;
        }

        // A transition that fades, blurs or zooms changes brightness and sharpness more than
        // layout, so stillness is judged on the pixels themselves, not on the layout hash.
        for (int attempt = 0; attempt < CONFIRM_ATTEMPTS; attempt++) {
            if (attempt > 0) capture.awaitQuietScreen(PIXEL_QUIET, PIXEL_MAX_WAIT);
            long hiddenAt = overlay.hideForCapture();
            // The first frame after hiding can still be on its way with the panel in it.
            Bitmap first = capture.captureFrameAfter(hiddenAt + HIDE_FRAME_GAP);
            if (first == null) { overlay.showAfterCapture(); return failCapture(node, false); }
            SystemClock.sleep(CONFIRM_DELAY);
            Bitmap second = capture.captureFrameAfter(hiddenAt + HIDE_FRAME_GAP + CONFIRM_DELAY);
            overlay.showAfterCapture();
            long[] h1 = imageHash(first);
            boolean still = true;
            if (second != null) {
                long[] h2 = imageHash(second);
                still = isStill(first, second)
                        && (h1 == null || h2 == null || differingBits(h1, h2) <= SAME_IMAGE_BITS);
                second.recycle();
            }
            if (h1 == null) { first.recycle(); return failCapture(node, true); }   // blank / FLAG_SECURE
            if (!still) {
                first.recycle();                                             // still changing: retry
                continue;
            }
            return saveShot(node, a, first, h1, false);
        }
        // Never went still (an animation or video). Save a best-effort frame so the screen
        // isn't lost, and say so in the report.
        long hiddenAt = overlay.hideForCapture();
        Bitmap frame = capture.captureFrameAfter(hiddenAt + HIDE_FRAME_GAP);
        overlay.showAfterCapture();
        if (frame == null) return failCapture(node, false);
        long[] h = imageHash(frame);
        if (h == null) { frame.recycle(); return failCapture(node, true); }
        return saveShot(node, a, frame, h, true);
    }

    /**
     * True when two frames are the same to the eye: almost no sampled pixel changed in
     * brightness. A blinking text cursor is small enough to pass; a fade, blur or slide isn't.
     */
    static boolean isStill(Bitmap a, Bitmap b) {
        int w = Math.min(a.getWidth(), b.getWidth()), h = Math.min(a.getHeight(), b.getHeight());
        int top = (int) (h * STATUS_BAR_FRACTION);               // the clock and icons tick
        int[] ra = new int[w], rb = new int[w];
        int samples = 0, changed = 0;
        for (int y = top; y < h; y += STILL_STEP) {
            a.getPixels(ra, 0, w, 0, y, w, 1);
            b.getPixels(rb, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += STILL_STEP) {
                samples++;
                if (Math.abs(luma(ra[x]) - luma(rb[x])) > STILL_LUMA) changed++;
            }
        }
        return changed <= samples * STILL_SHARE;
    }

    private static int luma(int c) {
        return (((c >> 16) & 0xFF) * 30 + ((c >> 8) & 0xFF) * 59 + (c & 0xFF) * 11) / 100;
    }

    private boolean saveShot(Node node, ScreenAnalyzer.Result a, Bitmap bitmap, long[] image, boolean moving) {
        if (lastCapturedImage != null && differingBits(image, lastCapturedImage) <= SAME_IMAGE_BITS) {
            Crawler.duplicatesSkipped++;
            Node same = lastShotKey != null ? nodes.get(lastShotKey) : null;
            node.outcome = RunReport.Outcome.DUPLICATE;
            node.sameAs = same != null ? same.title : null;
            bitmap.recycle();
            Crawler.notifyChanged();
            return true;                              // identical to the last shot: count as done
        }
        lastCapturedImage = image;
        lastShotKey = node.key;
        node.captureFails = 0;
        judge(node, a);
        if (moving && node.outcome == RunReport.Outcome.SAVED) node.outcome = RunReport.Outcome.MOVING;
        recordElements(node, a, bitmap);
        node.thumb = store.saveThumb(bitmap, node.order);
        node.shot = store.save(bitmap, node.folder, firstNonEmpty(a.title, node.title, FOLDER_DEFAULT),
                TextUtils.join("\n", a.text));
        store.saveMap(appMap());
        Crawler.shotCount++;
        saveRun();
        Crawler.folderCount = shotFolders();
        Crawler.status(getString(R.string.status_saved, node.folder));
        return true;
    }

    /** Folders holding a screenshot of this run, a continued run's earlier part included. */
    private int shotFolders() {
        java.util.Set<String> folders = new java.util.HashSet<>();
        for (Node n : nodes.values()) if (n.shot != null) folders.add(n.folder);
        return folders.size();
    }

    private static void recordElements(Node node, ScreenAnalyzer.Result a, Bitmap bitmap) {
        node.shotWidth = bitmap.getWidth();
        node.shotHeight = bitmap.getHeight();
        node.shown.clear();
        for (ScreenAnalyzer.Candidate c : a.candidates) {
            if (c.bounds == null) continue;
            Shown s = new Shown();
            s.signature = c.signature;
            s.label = c.label;
            s.kind = c.editable ? "field" : c.nav ? "tab" : c.listItem ? "row" : "button";
            s.bounds = new Rect(c.bounds);
            node.shown.add(s);
        }
        // Reading order: top to bottom, then left to right.
        node.shown.sort((x, y) -> x.bounds.top != y.bounds.top
                ? x.bounds.top - y.bounds.top : x.bounds.left - y.bounds.left);
    }

    /** Stops retrying a window that can't be captured after a few tries, and says why. */
    private boolean failCapture(Node node, boolean blank) {
        node.outcome = blank ? RunReport.Outcome.BLANK : RunReport.Outcome.NOT_CAPTURED;
        return ++node.captureFails >= MAX_CAPTURE_FAILS;
    }

    /** What the screenshot is likely to show, judged from the screen it was taken of. */
    private void judge(Node node, ScreenAnalyzer.Result a) {
        node.note = a.networkError ? a.networkMessage : null;
        if (!isOnline()) {
            node.outcome = RunReport.Outcome.OFFLINE;
        } else if (a.networkError) {
            node.outcome = RunReport.Outcome.LOAD_ERROR;
        } else if (a.loading) {
            node.outcome = RunReport.Outcome.STILL_LOADING;
        } else if (a.text.isEmpty() && !a.drawnContent) {
            node.outcome = RunReport.Outcome.NO_TEXT;
        } else {
            node.outcome = RunReport.Outcome.SAVED;
        }
    }

    // ---- Network ------------------------------------------------------------

    private boolean isOnline() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return true;
        Network network = cm.getActiveNetwork();
        NetworkCapabilities caps = network == null ? null : cm.getNetworkCapabilities(network);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    private void enterNetworkWait() {
        Crawler.state = Crawler.State.WAITING_NETWORK;
        Crawler.status(getString(R.string.status_network_wait));
        reschedule(WAIT_POLL_DELAY);
    }

    // ---- App map ------------------------------------------------------------

    /**
     * The app's structure as found so far: each screen under the one it was first opened from,
     * with its screenshot and the element tapped to open it, then links to screens found earlier.
     */
    private String appMap() {
        Map<String, List<Node>> children = new HashMap<>();
        List<Node> tops = new ArrayList<>();
        for (Node n : nodes.values()) {
            if (n.parentKey == null || !nodes.containsKey(n.parentKey)) tops.add(n);
            else children.computeIfAbsent(n.parentKey, k -> new ArrayList<>()).add(n);
        }
        java.util.Comparator<Node> byOrder = (x, y) -> x.order - y.order;
        tops.sort(byOrder);
        for (List<Node> list : children.values()) list.sort(byOrder);

        StringBuilder out = new StringBuilder();
        out.append(Crawler.targetLabel).append(" (").append(Crawler.targetPackage).append(")\n");
        out.append(nodes.size()).append(" screens, ").append(Crawler.shotCount).append(" screenshots\n\n");
        Set<String> printed = new HashSet<>();
        for (Node top : tops) appendNode(out, top, null, 0, children, printed);
        return out.toString();
    }

    private void appendNode(StringBuilder out, Node n, String via, int depth,
                            Map<String, List<Node>> children, Set<String> printed) {
        if (!printed.add(n.key)) return;
        String indent = repeat("    ", depth);
        out.append(indent);
        if (via != null) out.append("[").append(via).append("] -> ");
        out.append(n.title);
        if (n.shot != null) out.append("   (").append(n.folder).append("/").append(n.shot).append(")");
        out.append("\n");
        List<Node> kids = children.get(n.key);
        Set<String> childKeys = new HashSet<>();
        if (kids != null) for (Node k : kids) childKeys.add(k.key);
        // Taps that change this screen in place, then taps that lead to screens listed elsewhere.
        Set<String> inPlace = new java.util.LinkedHashSet<>();
        Set<String> links = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, String> e : n.edges.entrySet()) {
            String target = e.getValue();
            if (childKeys.contains(target)) continue;
            Node t = nodes.get(target);
            if (t == null) continue;
            String label = firstNonEmpty(n.edgeLabels.get(e.getKey()), "(unlabelled)");
            if (target.equals(n.key)) inPlace.add(label);
            else links.add("[" + label + "] => see " + t.title);
        }
        if (!inPlace.isEmpty()) {
            out.append(indent).append("    in place: ").append(TextUtils.join(", ", inPlace)).append("\n");
        }
        for (String link : links) out.append(indent).append("    ").append(link).append("\n");
        if (kids == null) return;
        for (Node k : kids) {
            String label = null;
            for (Map.Entry<String, String> e : n.edges.entrySet()) {
                if (e.getValue().equals(k.key)) { label = n.edgeLabels.get(e.getKey()); break; }
            }
            appendNode(out, k, firstNonEmpty(label, "(unlabelled)"), depth + 1, children, printed);
        }
    }

    /** The run's report, built from the same tree as the app map. */
    private RunReport report(String why) {
        Map<String, List<Node>> children = new HashMap<>();
        List<Node> tops = new ArrayList<>();
        for (Node n : nodes.values()) {
            if (n.parentKey == null || !nodes.containsKey(n.parentKey)) tops.add(n);
            else children.computeIfAbsent(n.parentKey, k -> new ArrayList<>()).add(n);
        }
        java.util.Comparator<Node> byOrder = (x, y) -> x.order - y.order;
        tops.sort(byOrder);
        for (List<Node> list : children.values()) list.sort(byOrder);

        RunReport r = new RunReport();
        r.appLabel = Crawler.targetLabel;
        r.appPackage = Crawler.targetPackage;
        r.endReason = why;
        r.picturesPath = ScreenshotStore.displayPath(Crawler.targetLabel);
        r.startedAt = runStartedAt;
        r.endedAt = System.currentTimeMillis();
        r.permissionsGranted = Crawler.permissionsGranted;
        Set<String> added = new HashSet<>();
        for (Node top : tops) addEntries(r, top, 0, new ArrayList<>(), children, added);
        return r;
    }

    private void addEntries(RunReport r, Node n, int depth, List<String> path,
                            Map<String, List<Node>> children, Set<String> added) {
        if (!added.add(n.key)) return;
        RunReport.Entry e = new RunReport.Entry();
        e.id = n.order;
        e.depth = depth;
        e.title = n.title;
        e.via = depth == 0 ? null : n.via;
        e.path.addAll(path);
        e.folder = n.folder;
        e.shot = n.shot;
        e.fullShot = n.fullShot;
        e.clip = n.clip;
        e.thumb = n.thumb;
        e.outcome = n.outcome;
        e.note = n.note;
        e.sameAs = n.sameAs;
        e.auth = n.auth;
        e.shotWidth = n.shotWidth;
        e.shotHeight = n.shotHeight;
        for (Shown s : n.shown) {
            RunReport.Element el = new RunReport.Element();
            el.label = s.label;
            el.kind = s.kind;
            el.bounds = new int[]{s.bounds.left, s.bounds.top, s.bounds.right, s.bounds.bottom};
            el.tried = n.tried.contains(s.signature);
            String target = n.edges.get(s.signature);
            Node t = target == null ? null : nodes.get(target);
            if (t == n) el.inPlace = true;
            else if (t != null) { el.target = t.order; el.targetTitle = t.title; }
            e.elements.add(el);
        }
        if (n.parentKey != null && nodes.containsKey(n.parentKey)) e.parent = nodes.get(n.parentKey).order;
        List<Node> kids = children.get(n.key);
        Set<String> childKeys = new HashSet<>();
        if (kids != null) for (Node k : kids) childKeys.add(k.key);
        Set<String> linked = new HashSet<>();
        for (Map.Entry<String, String> edge : n.edges.entrySet()) {
            Node t = nodes.get(edge.getValue());
            if (t == null || childKeys.contains(t.key)) continue;
            String label = firstNonEmpty(n.edgeLabels.get(edge.getKey()), "(unlabelled)");
            if (t == n) {
                if (!e.inPlace.contains(label)) e.inPlace.add(label);
            } else if (linked.add(t.key)) {
                e.links.add(new String[]{label, String.valueOf(t.order), t.title});
            }
        }
        r.entries.add(e);
        if (kids == null) return;
        List<String> below = new ArrayList<>(path);
        below.add(n.title);
        for (Node k : kids) addEntries(r, k, depth + 1, below, children, added);
    }

    // ---- Saved runs ---------------------------------------------------------

    private static File savedRunFile(android.content.Context context, String pkg) {
        return new File(new File(context.getFilesDir(), "runs"), pkg + ".json");
    }

    /** Screens found by the saved, unfinished run of this app, or 0 when there is none. */
    public static int savedRunScreens(android.content.Context context, String pkg) {
        File f = savedRunFile(context, pkg);
        if (!f.isFile()) return 0;
        try {
            return new JSONObject(readText(f)).getJSONArray("nodes").length();
        } catch (IOException | JSONException e) {
            return 0;
        }
    }

    static void deleteSavedRun(android.content.Context context, String pkg) {
        //noinspection ResultOfMethodCallIgnored
        savedRunFile(context, pkg).delete();
    }

    private static String readText(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return new String(b, StandardCharsets.UTF_8);
    }

    /** Writes the map of screens found so far, so a stopped run can be continued later. */
    private void saveRun() {
        try {
            JSONObject o = new JSONObject();
            o.put("startedAt", runStartedAt);
            o.put("root", root == null ? JSONObject.NULL : root.key);
            o.put("home", home == null ? JSONObject.NULL : home.key);
            o.put("shots", Crawler.shotCount);
            o.put("folders", Crawler.folderCount);
            o.put("duplicates", Crawler.duplicatesSkipped);
            o.put("permissions", Crawler.permissionsGranted);
            o.put("fromHere", Crawler.fromHere);
            o.put("aliases", new JSONObject(aliases));
            o.put("skippedAuth", new JSONArray(skippedAuth));
            o.put("groupRepeats", new JSONObject(groupRepeats));
            o.put("groupsDone", new JSONArray(groupsDone));
            JSONArray list = new JSONArray();
            for (Node n : nodes.values()) list.put(nodeJson(n));
            o.put("nodes", list);
            File f = savedRunFile(this, Crawler.targetPackage);
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private boolean loadRun() {
        try {
            JSONObject o = new JSONObject(readText(savedRunFile(this, Crawler.targetPackage)));
            nodes.clear();
            JSONArray list = o.getJSONArray("nodes");
            for (int i = 0; i < list.length(); i++) {
                Node n = nodeFrom(list.getJSONObject(i));
                nodes.put(n.key, n);
            }
            root = o.isNull("root") ? null : nodes.get(o.getString("root"));
            home = o.isNull("home") ? null : nodes.get(o.getString("home"));
            runStartedAt = o.getLong("startedAt");
            Crawler.shotCount = o.getInt("shots");
            Crawler.folderCount = o.optInt("folders");
            Crawler.duplicatesSkipped = o.getInt("duplicates");
            Crawler.permissionsGranted = o.getInt("permissions");
            Crawler.fromHere = o.optBoolean("fromHere");
            JSONObject al = o.getJSONObject("aliases");
            for (java.util.Iterator<String> it = al.keys(); it.hasNext(); ) {
                String k = it.next();
                aliases.put(k, al.getString(k));
            }
            JSONArray sk = o.getJSONArray("skippedAuth");
            for (int i = 0; i < sk.length(); i++) skippedAuth.add(sk.getString(i));
            // Saved before look-alike sets existed: start them empty.
            JSONObject repeats = o.optJSONObject("groupRepeats");
            for (java.util.Iterator<String> it = repeats == null ? null : repeats.keys();
                 it != null && it.hasNext(); ) {
                String k = it.next();
                groupRepeats.put(k, repeats.getInt(k));
            }
            JSONArray done = o.optJSONArray("groupsDone");
            for (int i = 0; done != null && i < done.length(); i++) groupsDone.add(done.getString(i));
            // Screens that ran out of tries last time get another chance.
            for (Node n : nodes.values()) n.frontierTries = 0;
            return !nodes.isEmpty();
        } catch (IOException | JSONException | RuntimeException e) {
            nodes.clear();
            aliases.clear();
            skippedAuth.clear();
            groupRepeats.clear();
            groupsDone.clear();
            root = null;
            home = null;
            runStartedAt = System.currentTimeMillis();
            Crawler.resetCounters();
            return false;
        }
    }

    private static JSONObject nodeJson(Node n) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("key", n.key).put("title", n.title).put("folder", n.folder);
        o.put("parent", n.parentKey == null ? JSONObject.NULL : n.parentKey);
        o.put("shot", n.shot == null ? JSONObject.NULL : n.shot);
        o.put("fullShot", n.fullShot == null ? JSONObject.NULL : n.fullShot);
        o.put("clip", n.clip == null ? JSONObject.NULL : n.clip);
        o.put("thumb", n.thumb == null ? JSONObject.NULL : n.thumb);
        o.put("via", n.via == null ? JSONObject.NULL : n.via);
        o.put("note", n.note == null ? JSONObject.NULL : n.note);
        o.put("sameAs", n.sameAs == null ? JSONObject.NULL : n.sameAs);
        o.put("order", n.order).put("captured", n.captured).put("exhausted", n.exhausted)
                .put("listDone", n.listDone).put("auth", n.auth).put("scrolledToEnd", n.scrolledToEnd)
                .put("taps", n.taps).put("gridTaps", n.gridTaps).put("outcome", n.outcome.name())
                .put("w", n.shotWidth).put("h", n.shotHeight);
        o.put("actions", new JSONArray(n.actions));
        o.put("tried", new JSONArray(n.tried));
        o.put("listActions", new JSONArray(n.listActions));
        o.put("edges", new JSONObject(n.edges));
        o.put("edgeLabels", new JSONObject(n.edgeLabels));
        o.put("templateCounts", new JSONObject(n.listTemplateCounts));
        o.put("templateNodes", new JSONObject(n.listTemplateNodes));
        o.put("actionGroups", new JSONObject(n.actionGroups));
        JSONArray shown = new JSONArray();
        for (Shown s : n.shown) {
            shown.put(new JSONObject().put("sig", s.signature).put("label", s.label == null ? "" : s.label)
                    .put("kind", s.kind).put("b", new JSONArray(new int[]{s.bounds.left, s.bounds.top,
                            s.bounds.right, s.bounds.bottom})));
        }
        o.put("shown", shown);
        return o;
    }

    private static Node nodeFrom(JSONObject o) throws JSONException {
        Node n = new Node();
        n.key = o.getString("key");
        n.title = o.getString("title");
        n.folder = o.getString("folder");
        n.parentKey = o.isNull("parent") ? null : o.getString("parent");
        n.shot = o.isNull("shot") ? null : o.getString("shot");
        n.fullShot = o.isNull("fullShot") ? null : o.getString("fullShot");
        n.clip = o.isNull("clip") ? null : o.getString("clip");
        n.thumb = o.isNull("thumb") ? null : o.getString("thumb");
        n.via = o.isNull("via") ? null : o.getString("via");
        n.note = o.isNull("note") ? null : o.getString("note");
        n.sameAs = o.isNull("sameAs") ? null : o.getString("sameAs");
        n.order = o.getInt("order");
        n.captured = o.getBoolean("captured");
        n.exhausted = o.getBoolean("exhausted");
        n.listDone = o.getBoolean("listDone");
        n.auth = o.getBoolean("auth");
        n.scrolledToEnd = o.getBoolean("scrolledToEnd");
        n.taps = o.getInt("taps");
        n.gridTaps = o.getInt("gridTaps");
        n.outcome = RunReport.Outcome.valueOf(o.getString("outcome"));
        n.shotWidth = o.getInt("w");
        n.shotHeight = o.getInt("h");
        addAll(n.actions, o.getJSONArray("actions"));
        addAll(n.tried, o.getJSONArray("tried"));
        addAll(n.listActions, o.getJSONArray("listActions"));
        putAll(n.edges, o.getJSONObject("edges"));
        putAll(n.edgeLabels, o.getJSONObject("edgeLabels"));
        putAll(n.listTemplateNodes, o.getJSONObject("templateNodes"));
        // Saved before look-alike sets existed: start them empty.
        JSONObject groups = o.optJSONObject("actionGroups");
        if (groups != null) putAll(n.actionGroups, groups);
        JSONObject tc = o.getJSONObject("templateCounts");
        for (java.util.Iterator<String> it = tc.keys(); it.hasNext(); ) {
            String k = it.next();
            n.listTemplateCounts.put(k, tc.getInt(k));
        }
        JSONArray shown = o.getJSONArray("shown");
        for (int i = 0; i < shown.length(); i++) {
            JSONObject s = shown.getJSONObject(i);
            Shown el = new Shown();
            el.signature = s.getString("sig");
            el.label = s.getString("label");
            el.kind = s.getString("kind");
            JSONArray b = s.getJSONArray("b");
            el.bounds = new Rect(b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3));
            n.shown.add(el);
        }
        return n;
    }

    private static void addAll(Set<String> into, JSONArray from) throws JSONException {
        for (int i = 0; i < from.length(); i++) into.add(from.getString(i));
    }

    private static void putAll(Map<String, String> into, JSONObject from) throws JSONException {
        for (java.util.Iterator<String> it = from.keys(); it.hasNext(); ) {
            String k = it.next();
            into.put(k, from.getString(k));
        }
    }

    private static String repeat(String s, int times) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < times; i++) b.append(s);
        return b.toString();
    }

    // ---- Helpers ------------------------------------------------------------

    private ScreenAnalyzer.Result analyze(AccessibilityNodeInfo root) {
        return ScreenAnalyzer.analyze(
                root, getResources().getDisplayMetrics().heightPixels, currentActivity);
    }

    private static String pkgOf(AccessibilityNodeInfo root) {
        return root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
    }

    private static String nest(String parent, String name) {
        if (parent == null) return name;
        return parent + ScreenshotStore.SEPARATOR + name.replace(ScreenshotStore.SEPARATOR, " ");
    }

    private static String firstNonEmpty(String... options) {
        for (String s : options) if (s != null && !s.isEmpty()) return s;
        return "";
    }

    private static long[] imageHash(Bitmap bitmap) {
        int top = (int) (bitmap.getHeight() * STATUS_BAR_FRACTION);
        Bitmap body = Bitmap.createBitmap(bitmap, 0, top, bitmap.getWidth(), bitmap.getHeight() - top);
        Bitmap small = Bitmap.createScaledBitmap(body, HASH_WIDTH, HASH_HEIGHT, true);
        if (body != bitmap) body.recycle();
        int[] pixels = new int[HASH_WIDTH * HASH_HEIGHT];
        small.getPixels(pixels, 0, HASH_WIDTH, 0, 0, HASH_WIDTH, HASH_HEIGHT);
        small.recycle();

        int min = 255, max = 0;
        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            int luma = (((c >> 16) & 0xFF) * 30 + ((c >> 8) & 0xFF) * 59 + (c & 0xFF) * 11) / 100;
            pixels[i] = luma;
            if (luma < min) min = luma;
            if (luma > max) max = luma;
        }
        if (max - min < BLANK_LUMA_RANGE) return null;

        long[] hash = new long[(HASH_WIDTH - 1) * HASH_HEIGHT / 64];
        int bit = 0;
        for (int y = 0; y < HASH_HEIGHT; y++) {
            for (int x = 0; x < HASH_WIDTH - 1; x++, bit++) {
                if (pixels[y * HASH_WIDTH + x] > pixels[y * HASH_WIDTH + x + 1]) {
                    hash[bit / 64] |= 1L << (bit % 64);
                }
            }
        }
        return hash;
    }

    private static int differingBits(long[] a, long[] b) {
        int bits = 0;
        for (int i = 0; i < a.length; i++) bits += Long.bitCount(a[i] ^ b[i]);
        return bits;
    }
}
