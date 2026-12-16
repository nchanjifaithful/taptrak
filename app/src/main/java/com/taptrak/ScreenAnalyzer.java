package com.taptrak;

import android.graphics.Rect;
import android.os.Build;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Reads one window's accessibility tree in a single pass and reports what the
 * engine needs: an identity for the screen, the elements worth tapping, and
 * whether the screen is asking the user to sign in.
 *
 * <p>A screen's identity is its structure (view types and ids), its visible labels
 * and which tabs are selected. Positions and numbers are left out, so a counter
 * ticking over doesn't make a screen look new, while different text or a tab does.
 */
final class ScreenAnalyzer {

    private static final int MAX_DEPTH = 40;
    /** Elements alike enough, and this many on screen, form a set a few can stand in for. */
    private static final int MIN_ALIKE = 4;
    /** Items that lead out of a set rather than being one more of it: "Custom…", "See all". */
    private static final Pattern SET_EXIT = Pattern.compile(
            ".*(…|\\.\\.\\.)|(custom|more|see all|view all|show all|all|other|others|add|new|"
                    + "create|edit|manage|filter|filters|sort|search)\\b.*");
    private static final int MAX_NODES = 2500;
    private static final int MAX_TEXT_TOKEN = 30;
    /** Longest element label kept for folder names. */
    private static final int MAX_LABEL = 40;
    /** Full on-screen text dumped alongside each screenshot. */
    private static final int MAX_SCREEN_TEXT_LINES = 600;
    private static final int MAX_SCREEN_TEXT_LEN = 300;
    private static final int MAX_LIST_TEXT_TOKENS = 12;
    private static final int MAX_TAB_GROUP = 12;
    /** Tab bars in the lower part of the screen stay put across the app's sections. */
    private static final float BOTTOM_BAR_FROM = 0.6f;
    /** A row of tappable siblings this low on the screen is a navigation bar. */
    private static final float BAR_FROM = 0.82f;
    private static final int MIN_BAR_ITEMS = 3;
    /** Share of the screen's width a tab bar spans. */
    private static final float BAR_SPAN = 0.7f;
    private static final int MAX_BAR_SCAN = 40;

    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern NAV_CONTAINER = Pattern.compile(
            "bottomnav|bottom_nav|bottombar|bottom_bar|navigationbar|navigationrail|tablayout"
                    + "|tab_layout|tabrow|tabbar|tab_bar|navigationview|nav_view|navview");
    private static final Pattern DRAWN = Pattern.compile("WebView|SurfaceView|TextureView");
    /** Short status lines an app shows while content is on its way. */
    private static final Pattern LOADING_TEXT = Pattern.compile(
            "^(loading|please wait|fetching|connecting|refreshing|syncing|chargement|cargando)\\b.{0,20}$");
    /** Messages that a page couldn't load its content, usually for want of a connection. */
    private static final Pattern NETWORK_ERROR = Pattern.compile(
            "no internet|no connection|not connected|you'?re offline|you are offline|currently offline"
                    + "|check your (internet |network )?connection|network error|network is unavailable"
                    + "|connection (failed|error|lost|timed out|problem)|unable to connect|couldn'?t connect"
                    + "|can'?t connect|could not connect|failed to load|couldn'?t load|could not load"
                    + "|unable to load|something went wrong|server error|request timed out"
                    + "|err_internet_disconnected|err_name_not_resolved|webpage not available"
                    + "|pas de connexion|sin conexi[oó]n");
    private static final Pattern TOGGLE = Pattern.compile("Switch|CheckBox|RadioButton|ToggleButton");
    /** Never tapped, because they end the session or destroy data. */
    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "\\b(log ?out|sign ?out|delete|uninstall|deactivate|close account|remove account)\\b");
    /** Only exact labels: "Pay" commits an action, while "Payments" just opens a screen. */
    private static final Pattern COMMITS = Pattern.compile(
            "^(pay( now)?|buy( now)?|send|confirm( payment)?|place order|complete purchase"
                    + "|subscribe( now)?|checkout|check out|call|call now|block|reset)$");
    /**
     * Language choices, by their own name or in English. Picking one switches the whole app to
     * another language, and the crawl would then capture every screen again in that language.
     */
    private static final Pattern LANGUAGE = Pattern.compile(
            "^(english|fran[cç]ais|french|espa[nñ]ol|spanish|deutsch|german|italiano|italian"
                    + "|portugu[eê]s|portuguese|nederlands|dutch|polski|polish|t[uü]rk[cç]e|turkish"
                    + "|svenska|swedish|dansk|danish|norsk|norwegian|suomi|finnish|[cč]e[sš]tina|czech"
                    + "|rom[aâ]n[aă]|romanian|magyar|hungarian|ελληνικά|greek|русский|russian"
                    + "|українська|ukrainian|العربية|arabic|עברית|hebrew|हिन्दी|hindi|বাংলা|bengali"
                    + "|中文|简体中文|繁體中文|chinese|日本語|japanese|한국어|korean|ไทย|thai"
                    + "|ti[eế]ng vi[eệ]t|vietnamese|bahasa indonesia|indonesian|bahasa melayu|malay"
                    + "|kiswahili|swahili|hausa|yor[uù]b[aá]|yoruba|igbo|amharic|አማርኛ|afrikaans"
                    + "|filipino|tagalog|فارسی|persian|اردو|urdu)( ?\\(.*\\))?$");
    /** Pressing Back does the same job, without spending a tap. */
    private static final Pattern RETREAT = Pattern.compile("^(back|navigate up|close|cancel|dismiss|scrim)$");
    private static final Pattern CREDENTIAL_FIELD = Pattern.compile(
            "e-?mail|user ?name|phone|mobile number|login|account");
    private static final Pattern CODE_FIELD = Pattern.compile(
            "\\botp\\b|one.time|verification code|verify code|passcode|\\bpin\\b|captcha|2fa");
    private static final Pattern AUTH_ACTION = Pattern.compile(
            "sign ?in|log ?in|login|sign ?up|register|create account|verify");
    private static final Pattern AUTH_PROVIDER = Pattern.compile(
            "(continue|sign in|sign up|log in) with");

    static final class Candidate {
        AccessibilityNodeInfo node;
        String signature;
        String label;
        int priority;
        int top;
        /** Where it is on screen, for the report's annotations. */
        Rect bounds;
        boolean editable;
        boolean nav;
        boolean bottomBar;
        boolean selected;
        boolean listItem;
        /** Set when several elements on screen look alike (category tiles, rows, days): its set. */
        String group;
        /** What a set of look-alike elements shares: kind and size, kind and width, kind and height. */
        String shape, shapeWide, shapeTall;
        int height;
        boolean narrow;
    }

    static final class Result {
        String hash;
        /** Layout identity: structure and tabs only, no text or values. */
        String structuralKey;
        /**
         * The page's template: its layout with runs of the same element folded to one and
         * nothing selected, so pages that differ only in how much they list compare equal.
         */
        String templateKey;
        /**
         * The page's layout and title with nothing selected: a calendar with another day picked is
         * the same. The title tells apart list pages of apps that expose no view ids, whose layouts
         * alone can match.
         */
        String layoutKey;
        /** Screen identity for the graph: the layout plus the page's title. */
        String pageKey;
        String activity;
        final Set<String> structure = new TreeSet<>();
        final Set<String> labels = new TreeSet<>();
        final Set<String> selected = new TreeSet<>();
        /** Every visible piece of text and content-description, in reading order. */
        final List<String> text = new ArrayList<>();
        String title = "";
        final List<Candidate> candidates = new ArrayList<>();
        AccessibilityNodeInfo scrollable;
        /** Where the scrolling area is on screen. */
        Rect scrollBounds;
        boolean auth;
        boolean loading;
        /** The screen says it couldn't load something, usually for want of a connection. */
        boolean networkError;
        /** The line that said so. */
        String networkMessage;
        /** Web, canvas or video content, whose insides accessibility can't describe. */
        boolean drawnContent;
    }

    private final Result result = new Result();
    private final List<String> listTexts = new ArrayList<>();
    /** Labels of the fixed (non-list) controls: what a screen offers, which tells screens apart. */
    private final Set<String> controls = new TreeSet<>();
    private final int screenHeight;
    private int screenWidth;
    private int visited;
    private int titleTop = Integer.MAX_VALUE;
    private boolean hasPassword, hasCredentialField, hasCodeField, hasAuthAction, hasProvider;
    private boolean hasProgress;
    private boolean hasLoadingText;
    private int scrollHeight;

    private ScreenAnalyzer(int screenHeight) { this.screenHeight = screenHeight; }

    static Result analyze(AccessibilityNodeInfo root, int screenHeight, String activity) {
        ScreenAnalyzer a = new ScreenAnalyzer(screenHeight);
        a.result.activity = activity;
        if (root != null) {
            Rect bounds = new Rect();
            root.getBoundsInScreen(bounds);
            a.screenWidth = bounds.width();
        }
        a.walk(root, 0, false, false);
        return a.finish();
    }

    private Result finish() {
        result.labels.addAll(listTexts);
        result.hash = Integer.toHexString((result.activity + "|"
                + TextUtils.join("|", result.structure) + "|"
                + TextUtils.join("|", result.labels) + "|"
                + TextUtils.join("|", result.selected)).hashCode());
        // Identity without labels: same layout with different data stays one node.
        result.structuralKey = Integer.toHexString((result.activity + "|S|"
                + TextUtils.join("|", result.structure) + "|T|"
                + TextUtils.join("|", result.selected)).hashCode());
        StringBuilder template = new StringBuilder(result.activity);
        String previous = null;
        for (String s : result.structure) {
            if (!s.equals(previous)) template.append('|').append(s);
            previous = s;
        }
        result.templateKey = Integer.toHexString(template.toString().hashCode());
        result.layoutKey = Integer.toHexString((result.activity + "|S|"
                + TextUtils.join("|", result.structure) + "|T|"
                + DIGITS.matcher(result.title).replaceAll("#")).hashCode());
        // Pages that share a template but have different titles, like two settings pages, differ.
        // So do pages offering different controls: apps built with Flutter or Compose expose no
        // view ids, so their class skeletons alone can't tell two screens apart.
        result.pageKey = result.structuralKey + "_"
                + Integer.toHexString((DIGITS.matcher(result.title).replaceAll("#") + "|C|"
                        + TextUtils.join("|", controls)).hashCode());
        result.auth = hasPassword || hasCodeField || hasProvider
                || (hasCredentialField && hasAuthAction);
        // A spinner, or a line saying content is loading. Determinate progress bars (a budget's
        // share spent, say) stay put and don't count.
        result.loading = hasProgress || hasLoadingText;
        groupAlike();
        Collections.sort(result.candidates, (a, b) -> a.priority != b.priority
                ? b.priority - a.priority
                : a.top - b.top);
        return result;
    }

    /**
     * Marks elements that come in a set of at least {@link #MIN_ALIKE}, so a few can stand in for
     * all. A set shares its kind and size, like list rows or calendar days; a row cut off at the
     * edge of the screen joins the taller rows of its width. Narrow items, like chips, need only
     * share their height, since their width follows their text. Full-width rows of different
     * heights, like a settings menu, are not a set.
     */
    private void groupAlike() {
        Map<String, Integer> counts = new HashMap<>();
        Map<String, Candidate> tallestOfWidth = new HashMap<>();
        Map<String, Integer> setTop = new HashMap<>();
        for (Candidate c : result.candidates) {
            if (c.shape == null) continue;
            counts.merge(c.shape, 1, Integer::sum);
            if (c.narrow) counts.merge(c.shapeTall, 1, Integer::sum);
        }
        for (Candidate c : result.candidates) {
            if (c.shape == null || counts.get(c.shape) < MIN_ALIKE) continue;
            Candidate t = tallestOfWidth.get(c.shapeWide);
            if (t == null || c.height > t.height) tallestOfWidth.put(c.shapeWide, c);
            setTop.merge(c.shapeWide, c.bounds.top, Math::min);
        }
        for (Candidate c : result.candidates) {
            if (c.shape == null) continue;
            String shape = null;
            Candidate set = tallestOfWidth.get(c.shapeWide);
            if (counts.get(c.shape) >= MIN_ALIKE) shape = c.shape;
            else if (set != null && c.height < set.height && (c.bounds.bottom >= screenHeight - 8
                    || c.bounds.bottom <= setTop.get(c.shapeWide) + 8)) shape = set.shape;   // cut off
            else if (c.narrow && counts.get(c.shapeTall) >= MIN_ALIKE) shape = c.shapeTall;
            if (shape != null) c.group = Integer.toHexString((result.layoutKey + "|" + shape).hashCode());
        }
    }

    private void walk(AccessibilityNodeInfo node, int depth, boolean inList, boolean inNav) {
        if (node == null || depth > MAX_DEPTH || visited >= MAX_NODES) return;
        visited++;
        if (!node.isVisibleToUser()) return;

        String cls = simpleClass(node);
        String id = viewId(node);
        boolean editable = node.isEditable();
        boolean scrollable = node.isScrollable();
        boolean navContainer = NAV_CONTAINER.matcher((cls + " " + id).toLowerCase(Locale.US)).find();

        result.structure.add(id.isEmpty() ? cls : cls + "#" + id);
        if (cls.contains("ProgressBar") && node.getRangeInfo() == null) hasProgress = true;
        if (DRAWN.matcher(cls).find()) result.drawnContent = true;
        if (scrollable) {
            // The page itself, not a banner carousel or chip row: the tallest scrolling area.
            Rect sr = new Rect();
            node.getBoundsInScreen(sr);
            if (sr.height() > scrollHeight && sr.height() > sr.width() / 3) {
                scrollHeight = sr.height();
                result.scrollable = node;
                result.scrollBounds = sr;
            }
        }

        String text = editable ? "" : trimmed(node.getText());
        String desc = trimmed(node.getContentDescription());
        addScreenText(trimmed(node.getText()));
        addScreenText(desc);
        addScreenText(hint(node));
        addLabel(text, inList);
        checkAuth(node, id, text, desc, editable);
        if (inNav && (node.isSelected() || node.isChecked())) {
            String label = !text.isEmpty() ? text : !desc.isEmpty() ? desc : firstText(node, 3);
            if (!label.isEmpty()) result.selected.add(DIGITS.matcher(label).replaceAll("#"));
        }
        if (node.isClickable() || editable) addCandidate(node, cls, id, text, desc, editable, inList, inNav);
        considerTitle(node, text.isEmpty() ? firstLine(desc) : text, inList);

        // Scrollable tab strips shouldn't count as list content.
        boolean childNav = inNav || navContainer || isTabGroup(node);
        boolean childList = (inList || scrollable) && !childNav;
        Set<Integer> bottomBar = childNav ? Collections.emptySet() : bottomBarChildren(node);
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            boolean barItem = bottomBar.contains(i);
            walk(node.getChild(i), depth + 1, childList && !barItem, childNav || barItem);
        }
    }

    /**
     * Children forming a bottom navigation bar: at least three tappable siblings in one row
     * along the bottom of the screen. Catches bars that report no selected state and no ids,
     * as Flutter and some Compose apps build them.
     */
    private Set<Integer> bottomBarChildren(AccessibilityNodeInfo parent) {
        int n = parent.getChildCount();
        if (n < MIN_BAR_ITEMS) return Collections.emptySet();
        Rect r = new Rect();
        java.util.Map<Integer, List<Integer>> rows = new java.util.HashMap<>();
        for (int i = 0; i < n && i < MAX_BAR_SCAN; i++) {
            AccessibilityNodeInfo child = parent.getChild(i);
            if (child == null || !child.isClickable() || !child.isVisibleToUser()) continue;
            child.getBoundsInScreen(r);
            if (r.top < screenHeight * BAR_FROM || r.height() <= 0) continue;
            if (TOGGLE.matcher(simpleClass(child)).find()) continue;
            rows.computeIfAbsent(r.bottom, k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> row : rows.values()) {
            if (row.size() >= MIN_BAR_ITEMS && isTabRow(parent, row)) return new java.util.HashSet<>(row);
        }
        return Collections.emptySet();
    }

    /**
     * Tabs span the width of the screen and are labelled, unlike a row of colour swatches or
     * pager dots that happens to sit low on the screen.
     */
    private boolean isTabRow(AccessibilityNodeInfo parent, List<Integer> row) {
        Rect r = new Rect();
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE, labelled = 0;
        for (int i : row) {
            AccessibilityNodeInfo child = parent.getChild(i);
            if (child == null) continue;
            child.getBoundsInScreen(r);
            left = Math.min(left, r.left);
            right = Math.max(right, r.right);
            String label = trimmed(child.getText());
            if (label.isEmpty()) label = trimmed(child.getContentDescription());
            if (label.isEmpty()) label = firstText(child, 3);
            if (!label.isEmpty()) labelled++;
        }
        return right - left >= screenWidth * BAR_SPAN && labelled * 2 > row.size();
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return (nl >= 0 ? s.substring(0, nl) : s).trim();
    }

    /** Tappable siblings with one selected: tabs, whatever the app built them from. */
    private static boolean isTabGroup(AccessibilityNodeInfo parent) {
        int n = parent.getChildCount();
        if (n < 2 || n > MAX_TAB_GROUP) return false;
        int tappable = 0;
        boolean anySelected = false;
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo child = parent.getChild(i);
            if (child == null || !child.isClickable()) continue;
            if (TOGGLE.matcher(simpleClass(child)).find()) return false;
            tappable++;
            if (child.isSelected() || child.isChecked()) anySelected = true;
        }
        return anySelected && tappable >= 2;
    }

    /** Keeps the real words shown on screen, not folded like the identity tokens. */
    private void addScreenText(String s) {
        if (s == null) return;
        s = s.trim();
        if (s.isEmpty() || s.length() > MAX_SCREEN_TEXT_LEN) return;
        if (result.text.size() >= MAX_SCREEN_TEXT_LINES) return;
        if (!result.text.isEmpty() && result.text.get(result.text.size() - 1).equals(s)) return;
        result.text.add(s);
        String lower = s.toLowerCase(Locale.ROOT);
        if (LOADING_TEXT.matcher(lower).find()) hasLoadingText = true;
        if (!result.networkError && s.length() <= 160 && NETWORK_ERROR.matcher(lower).find()) {
            result.networkError = true;
            result.networkMessage = firstLine(s);
        }
    }

    private void addLabel(String text, boolean inList) {
        if (text.isEmpty() || text.length() > MAX_TEXT_TOKEN) return;
        String normal = DIGITS.matcher(text).replaceAll("#");
        if (!inList) {
            result.labels.add(normal);
        } else if (listTexts.size() < MAX_LIST_TEXT_TOKENS) {
            listTexts.add(normal);
        }
    }

    private void checkAuth(AccessibilityNodeInfo node, String id, String text, String desc, boolean editable) {
        if (node.isPassword()) hasPassword = true;
        if (editable) {
            String field = (id + " " + desc + " " + hint(node) + " " + trimmed(node.getText()))
                    .toLowerCase(Locale.US);
            if (CODE_FIELD.matcher(field).find()) hasCodeField = true;
            if (CREDENTIAL_FIELD.matcher(field).find()) hasCredentialField = true;
        }
        if (text.isEmpty() && desc.isEmpty()) return;
        String label = (text + " " + desc).toLowerCase(Locale.US);
        if (label.length() < 60) {
            if (AUTH_ACTION.matcher(label).find()) hasAuthAction = true;
            if (AUTH_PROVIDER.matcher(label).find()) hasProvider = true;
        }
    }

    private void addCandidate(AccessibilityNodeInfo node, String cls, String id, String text,
                              String desc, boolean editable, boolean inList, boolean nav) {
        if (node.isPassword()) return;

        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.width() <= 0 || r.height() <= 0) return;

        String full = !text.isEmpty() ? text : !desc.isEmpty() ? desc : firstText(node, 3);
        // Flutter and Compose put a whole card's text in one description: the first line names it.
        String label = firstLine(full);
        if (label.length() > MAX_LABEL) label = label.substring(0, MAX_LABEL).trim();
        String lower = label.toLowerCase(Locale.US);
        if (DESTRUCTIVE.matcher(full.toLowerCase(Locale.US)).find()
                || DESTRUCTIVE.matcher(id.replace('_', ' ')).find()) return;
        if (COMMITS.matcher(lower).matches() || RETREAT.matcher(lower).matches()) return;
        if (LANGUAGE.matcher(lower).matches()) return;

        Candidate c = new Candidate();
        c.node = node;
        c.label = label;
        c.editable = editable;
        c.nav = nav;
        c.bottomBar = nav && r.top > screenHeight * BOTTOM_BAR_FROM;
        c.selected = nav && (node.isSelected() || node.isChecked());
        c.listItem = inList && !nav;
        c.top = r.top;
        c.bounds = new Rect(r);
        if (!inList && !nav && !editable && !label.isEmpty() && label.length() <= MAX_TEXT_TOKEN) {
            controls.add(DIGITS.matcher(label).replaceAll("#"));
        }
        // Every labelled row is its own element; unlabelled ones are told apart by position.
        // Numbers are folded so a label showing a live value ("Amount 12,345") stays one element.
        // Elements of one kind and size: a set of categories, list rows, calendar days.
        if (!nav && !editable && !SET_EXIT.matcher(lower).matches()) {
            c.shape = cls + "|" + id + "|" + r.width() / 16 + "x" + r.height() / 16;
            c.shapeWide = cls + "|" + id + "|w" + r.width() / 16;
            c.shapeTall = cls + "|" + id + "|h" + r.height() / 16;
            c.height = r.height();
            c.narrow = screenWidth > 0 && r.width() < screenWidth / 2;
        }
        c.signature = cls + "|" + id + "|" + DIGITS.matcher(full).replaceAll("#")
                + (label.isEmpty() ? "|" + r.left + "," + r.top : "");
        // Tabs come last: a tab's content is walked to the end before moving to the next tab.
        boolean toggle = node.isCheckable() || TOGGLE.matcher(cls).find();
        c.priority = nav ? 0 : editable ? 5 : toggle ? 1 : inList ? 3 : label.isEmpty() ? 2 : 4;
        result.candidates.add(c);
    }

    /** The screen's title is the highest short, non-interactive text outside any list. */
    private void considerTitle(AccessibilityNodeInfo node, String text, boolean inList) {
        if (inList || text.isEmpty() || text.length() > 40 || node.isClickable()) return;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.top < titleTop) {
            titleTop = r.top;
            result.title = text;
        }
    }

    private static String firstText(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth < 0) return "";
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            String text = trimmed(child.getText());
            if (text.isEmpty()) text = trimmed(child.getContentDescription());
            if (text.isEmpty()) text = firstText(child, depth - 1);
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    private static String simpleClass(AccessibilityNodeInfo node) {
        CharSequence c = node.getClassName();
        if (c == null) return "";
        String s = c.toString();
        return s.substring(s.lastIndexOf('.') + 1);
    }

    /** Resource id without its package, and with digits folded so item_1 and item_2 match. */
    private static String viewId(AccessibilityNodeInfo node) {
        String id = node.getViewIdResourceName();
        if (id == null) return "";
        int slash = id.indexOf('/');
        return DIGITS.matcher(slash >= 0 ? id.substring(slash + 1) : id).replaceAll("#");
    }

    private static String hint(AccessibilityNodeInfo node) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? trimmed(node.getHintText()) : "";
    }

    private static String trimmed(CharSequence s) { return s == null ? "" : s.toString().trim(); }
}
