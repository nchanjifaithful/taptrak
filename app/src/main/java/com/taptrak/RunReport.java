package com.taptrak;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A run's report: one HTML page listing every screen found, in the app's structure, with a
 * thumbnail of each screenshot and a plain note on any that may not show the screen as a user
 * would see it. Thumbnails are embedded, so the page stands alone when shared.
 */
final class RunReport {

    /** What became of a screen's screenshot. */
    enum Outcome {
        SAVED(null, "ok", null),
        DUPLICATE("Same as another", "skip",
                "Looked identical to the screenshot before it, so it wasn't saved again."),
        BLANK("Blank", "bad",
                "Captured as a blank, single-colour image, so nothing was saved. Either the screen"
                        + " hadn't drawn yet, or the app blocks screenshots of it."),
        NOT_CAPTURED("Not captured", "bad",
                "No screenshot could be taken. The screen may have closed before it was captured."),
        OFFLINE("Offline", "warn",
                "Taken while the device had no internet connection, so anything the screen loads"
                        + " from the network may be missing."),
        LOAD_ERROR("Load error", "warn", "The screen said it couldn't load its content."),
        MOVING("Still moving", "warn",
                "The screen kept changing for several seconds (an animation, video or transition),"
                        + " so the screenshot may have caught it mid-change."),
        STILL_LOADING("Still loading", "warn",
                "Still showing a loading indicator after 15 seconds, so it was captured as it was."),
        NO_TEXT("No text", "warn",
                "Nothing readable on the screen. It may be all images, or its content didn't load.");

        final String label;
        final String tone;
        final String explanation;

        Outcome(String label, String tone, String explanation) {
            this.label = label;
            this.tone = tone;
            this.explanation = explanation;
        }

        boolean needsLook() { return "warn".equals(tone) || "bad".equals(tone); }
    }

    static final class Entry {
        int id;
        int depth;
        String title;
        String via;
        /** Titles of the screens leading to this one, from the top of its tree. */
        final List<String> path = new ArrayList<>();
        String folder;
        String shot;
        String fullShot;
        String clip;
        String thumb;
        Outcome outcome;
        String note;
        String sameAs;
        boolean auth;
        final List<String[]> links = new ArrayList<>();   // {label, target id, target title}
        final List<String> inPlace = new ArrayList<>();
        /** The screen it was first opened from, or -1 at the top of a tree. */
        int parent = -1;
        int shotWidth;
        int shotHeight;
        final List<Element> elements = new ArrayList<>();
    }

    /** A tappable element on a captured screen. */
    static final class Element {
        String label;
        String kind;
        int[] bounds;
        boolean tried;
        boolean inPlace;
        int target = -1;
        String targetTitle;
    }

    String appLabel;
    String appPackage;
    String endReason;
    String picturesPath;
    long startedAt;
    long endedAt;
    int permissionsGranted;
    final List<Entry> entries = new ArrayList<>();

    String toHtml(File thumbDir) {
        int saved = 0, attention = 0, unsaved = 0;
        for (Entry e : entries) {
            if (e.shot != null) saved++;
            if (e.outcome.needsLook()) attention++;
            if (e.shot == null) unsaved++;
        }
        StringBuilder h = new StringBuilder(64 * 1024);
        h.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>").append(esc(appLabel)).append(" · TapTrak report</title>")
                .append("<style>").append(CSS).append("</style></head><body><main>");

        h.append("<header><p class=\"kicker\">TapTrak capture report</p><h1>")
                .append(esc(appLabel)).append("</h1><p class=\"sub\">")
                .append(esc(appPackage)).append(" · ").append(esc(when(startedAt)))
                .append(" · ").append(esc(duration(endedAt - startedAt))).append("</p>")
                .append("<p class=\"end\">").append(esc(endReason)).append("</p></header>");

        h.append("<section class=\"stats\">");
        stat(h, entries.size(), "screens found", "");
        stat(h, saved, "screenshots saved", "");
        stat(h, attention, "need a look", attention > 0 ? "warn" : "");
        stat(h, unsaved, "without a screenshot", "");
        if (permissionsGranted > 0) stat(h, permissionsGranted, "permissions granted", "");
        h.append("</section>");
        h.append("<p class=\"where\">Full-size screenshots are in <b>").append(esc(picturesPath))
                .append("</b>, in the folders shown under each screen.</p>");

        if (attention > 0) {
            h.append("<section><h2>Needs a look <span class=\"count\">").append(attention)
                    .append("</span></h2><p class=\"lead\">These screenshots may not show the screen"
                            + " the way a user would see it.</p><div class=\"cards\">");
            for (Entry e : entries) if (e.outcome.needsLook()) card(h, e, thumbDir);
            h.append("</div></section>");
        }

        flowMap(h);

        h.append("<section><h2>All screens</h2><p class=\"lead\">In the app's structure: each screen"
                + " sits under the one it was first opened from.</p>");
        h.append("<div class=\"filters\" role=\"group\">")
                .append("<button class=\"on\" data-f=\"all\">All</button>")
                .append("<button data-f=\"look\">Needs a look</button>")
                .append("<button data-f=\"ok\">Captured fine</button></div><div class=\"tree\">");
        for (Entry e : entries) row(h, e, thumbDir);
        h.append("</div></section>");

        h.append("<section class=\"legend\"><h2>What the labels mean</h2><dl>");
        for (Outcome o : Outcome.values()) {
            if (o.label == null) continue;
            h.append("<dt><span class=\"badge ").append(o.tone).append("\">").append(esc(o.label))
                    .append("</span></dt><dd>").append(esc(o.explanation)).append("</dd>");
        }
        h.append("<dt><span class=\"badge info\">Sign-in</span></dt><dd>A sign-in screen."
                + " The capture waited for you to sign in, or skipped it when you asked.</dd>");
        h.append("</dl></section>");

        h.append("<div id=\"box\" hidden><div class=\"boxin\"><div class=\"shot\"><img alt=\"\">"
                + "<svg class=\"marks\"></svg></div><div class=\"key\"><h3></h3><p class=\"meta\"></p>"
                + "<ol></ol></div></div></div>");
        h.append("<script id=\"data\" type=\"application/json\">").append(toJson())
                .append("</script>");
        h.append("<script>").append(JS).append("</script></main></body></html>");
        return h.toString();
    }

    /** The flow map's frame; the page's script lays out and draws the tree from the data. */
    private void flowMap(StringBuilder h) {
        if (entries.isEmpty()) return;
        h.append("<section><h2>Flow map</h2><p class=\"lead\">Every screen found, under the screen it"
                + " was first opened from. Select one to see the way to it and everywhere it leads;"
                + " ± folds a branch. Drag to move; pinch, Ctrl + scroll or − + to zoom.</p>");
        h.append("<div class=\"flow\"><div class=\"tools\">"
                + "<input type=\"search\" id=\"find\" placeholder=\"Find a screen\" aria-label=\"Find a screen\">"
                + "<div class=\"seg\" role=\"group\"><button data-v=\"tree\" class=\"on\">Tree</button>"
                + "<button data-v=\"thumbs\">Thumbnails</button></div>"
                + "<button data-a=\"expand\">Expand all</button><button data-a=\"collapse\">Top levels</button>"
                + "<span class=\"grow\"></span><button data-z=\"out\" aria-label=\"Zoom out\">−</button>"
                + "<button data-z=\"in\" aria-label=\"Zoom in\">+</button><button data-z=\"fit\">Fit</button></div>"
                + "<svg id=\"flow\"><defs><marker id=\"ah\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\""
                + " markerWidth=\"7\" markerHeight=\"7\" orient=\"auto-start-reverse\"><path d=\"M0,0L10,5L0,10z\"/>"
                + "</marker></defs><g id=\"vp\"></g></svg><div class=\"pick\" hidden></div>"
                + "<div class=\"flowfoot\" id=\"flowfoot\"></div></div></section>");
    }

    /**
     * The run as data: every screen with its place in the tree, its screenshot, what became of it,
     * and each tappable element with its position and where it leads.
     */
    String toJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("app", appLabel);
            root.put("package", appPackage);
            root.put("startedAt", iso(startedAt));
            root.put("endedAt", iso(endedAt));
            root.put("startedAtMs", startedAt);
            root.put("endedAtMs", endedAt);
            root.put("permissionsGranted", permissionsGranted);
            root.put("ended", endReason);
            root.put("screenshotsFolder", picturesPath);
            JSONArray screens = new JSONArray();
            for (Entry e : entries) {
                JSONObject s = new JSONObject();
                s.put("id", e.id);
                s.put("title", e.title);
                s.put("parent", e.parent >= 0 && e.depth > 0 ? e.parent : JSONObject.NULL);
                s.put("openedWith", e.depth == 0 || e.via == null ? JSONObject.NULL : e.via);
                s.put("depth", e.depth);
                s.put("folder", e.folder);
                s.put("screenshot", e.shot == null ? JSONObject.NULL : e.folder + "/" + e.shot);
                if (e.fullShot != null) s.put("fullPage", e.folder + "/" + e.fullShot);
                if (e.clip != null) s.put("clip", e.folder + "/" + e.clip);
                s.put("outcome", e.outcome.name().toLowerCase(Locale.ROOT));
                if (e.outcome.label != null) s.put("outcomeLabel", e.outcome.label);
                String why = explain(e);
                if (!why.isEmpty()) s.put("note", why);
                if (e.sameAs != null) s.put("sameAs", e.sameAs);
                if (e.auth) s.put("signIn", true);
                if (e.shotWidth > 0) {
                    s.put("width", e.shotWidth);
                    s.put("height", e.shotHeight);
                }
                JSONArray els = new JSONArray();
                int n = 1;
                for (Element el : e.elements) {
                    JSONObject o = new JSONObject();
                    o.put("n", n++);
                    o.put("label", el.label == null ? "" : el.label);
                    o.put("kind", el.kind);
                    o.put("bounds", new JSONArray(new int[]{el.bounds[0], el.bounds[1], el.bounds[2], el.bounds[3]}));
                    if (el.target >= 0) {
                        o.put("leadsTo", el.target);
                        o.put("leadsToTitle", el.targetTitle);
                    } else if (el.inPlace) {
                        o.put("changesInPlace", true);
                    } else {
                        o.put("tried", el.tried);
                    }
                    els.put(o);
                }
                s.put("elements", els);
                JSONArray links = new JSONArray();
                for (String[] l : e.links) {
                    links.put(new JSONObject().put("label", l[0]).put("to", Integer.parseInt(l[1])));
                }
                s.put("alsoLeadsTo", links);
                screens.put(s);
            }
            root.put("screens", screens);
            return root.toString(1);
        } catch (JSONException ex) {
            return "{}";
        }
    }

    /**
     * The run as a Markdown index for the ZIP: the tree of screens, then each screen with its
     * screenshot, the way to it and what its tap targets do. Links point into screenshots/.
     */
    String toMarkdown() {
        StringBuilder m = new StringBuilder();
        int saved = 0;
        for (Entry e : entries) if (e.shot != null) saved++;
        m.append("# ").append(md(appLabel)).append(": app map\n\n");
        m.append("`").append(appPackage).append("` · captured ")
                .append(new java.text.SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(new Date(startedAt)))
                .append(" · ").append(md(endReason)).append("\n\n");
        m.append(entries.size()).append(" screens, ").append(saved).append(" screenshots. ")
                .append("`report.html` is the same map to browse; `map.json` is it for tools.\n\n");
        m.append("## Tree\n\n");
        for (Entry e : entries) {
            m.append(repeatMd("  ", e.depth)).append("- ");
            if (e.depth > 0 && e.via != null) m.append("*").append(md(e.via)).append("* → ");
            m.append("[").append(md(e.title)).append("](#s").append(e.id).append(")");
            if (e.shot == null) m.append(" (no screenshot)");
            m.append("\n");
        }
        m.append("\n## Screens\n");
        for (Entry e : entries) {
            m.append("\n<a id=\"s").append(e.id).append("\"></a>\n\n### ").append(md(e.title)).append("\n\n");
            m.append("Way there: ").append(md(route(e))).append("  \n");
            m.append("Folder: `").append(e.folder).append("/`");
            if (e.outcome.label != null) m.append("  \nNote: **").append(e.outcome.label).append("**. ").append(md(explain(e)));
            m.append("\n\n");
            if (e.shot != null) {
                String dir = "screenshots/" + e.folder + "/";
                m.append("![").append(md(e.title)).append("](<").append(dir).append(e.shot).append(">)\n\n");
                if (e.fullShot != null) m.append("Full page: [").append(md(e.fullShot)).append("](<").append(dir).append(e.fullShot).append(">)  \n");
                if (e.clip != null) m.append("Clip: [").append(md(e.clip)).append("](<").append(dir).append(e.clip).append(">)  \n");
            }
            if (!e.elements.isEmpty()) {
                m.append("\n| # | Tap target | Kind | Does |\n|---|---|---|---|\n");
                int n = 1;
                for (Element el : e.elements) {
                    String does = el.target >= 0 ? "opens [" + md(el.targetTitle) + "](#s" + el.target + ")"
                            : el.inPlace ? "changes this screen" : el.tried ? "nothing new" : "not tried";
                    m.append("| ").append(n++).append(" | ").append(cell(el.label == null || el.label.isEmpty()
                            ? "(unlabelled)" : el.label)).append(" | ").append(el.kind).append(" | ").append(does).append(" |\n");
                }
            }
        }
        return m.toString();
    }

    private static String md(String s) {
        return s == null ? "" : s.replaceAll("([\\\\`*_\\[\\]<>#|])", "\\\\$1").replace('\n', ' ');
    }

    private static String cell(String s) { return md(s); }

    private static String repeatMd(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    /** Whether a saved outcome name ("load_error") is one the report asks you to look at. */
    static boolean needsLook(String outcome) {
        try {
            return Outcome.valueOf(outcome.toUpperCase(Locale.ROOT)).needsLook();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** A run read back from its map.json, as saved in the history. */
    static RunReport fromJson(JSONObject o) throws JSONException {
        RunReport r = new RunReport();
        r.appLabel = o.optString("app", "App");
        r.appPackage = o.optString("package");
        r.endReason = o.optString("ended");
        r.picturesPath = o.optString("screenshotsFolder");
        r.startedAt = o.optLong("startedAtMs");
        r.endedAt = o.optLong("endedAtMs");
        r.permissionsGranted = o.optInt("permissionsGranted");
        JSONArray screens = o.getJSONArray("screens");
        Map<Integer, Entry> byId = new HashMap<>();
        for (int i = 0; i < screens.length(); i++) {
            JSONObject s = screens.getJSONObject(i);
            Entry e = new Entry();
            e.id = s.getInt("id");
            e.title = s.optString("title");
            e.parent = s.isNull("parent") ? -1 : s.getInt("parent");
            e.via = s.isNull("openedWith") ? null : s.optString("openedWith");
            e.depth = s.optInt("depth");
            e.folder = s.optString("folder");
            if (!s.isNull("screenshot")) e.shot = afterSlash(s.getString("screenshot"));
            if (s.has("fullPage")) e.fullShot = afterSlash(s.getString("fullPage"));
            if (s.has("clip")) e.clip = afterSlash(s.getString("clip"));
            try {
                e.outcome = Outcome.valueOf(s.optString("outcome", "saved").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                e.outcome = Outcome.SAVED;
            }
            // Maps saved before "sameAs" was written: a duplicate looked like its own title's screen.
            if (e.outcome == Outcome.DUPLICATE) e.sameAs = s.optString("sameAs", e.title);
            e.shotWidth = s.optInt("width");
            e.shotHeight = s.optInt("height");
            JSONArray els = s.optJSONArray("elements");
            for (int k = 0; els != null && k < els.length(); k++) {
                JSONObject j = els.getJSONObject(k);
                Element el = new Element();
                el.label = j.optString("label");
                el.kind = j.optString("kind");
                JSONArray b = j.getJSONArray("bounds");
                el.bounds = new int[]{b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3)};
                el.target = j.optInt("leadsTo", -1);
                el.targetTitle = j.optString("leadsToTitle", null);
                el.inPlace = j.optBoolean("changesInPlace");
                el.tried = j.optBoolean("tried", el.target >= 0 || el.inPlace);
                e.elements.add(el);
            }
            JSONArray links = s.optJSONArray("alsoLeadsTo");
            r.entries.add(e);
            byId.put(e.id, e);
            if (links != null) {
                for (int k = 0; k < links.length(); k++) {
                    JSONObject l = links.getJSONObject(k);
                    e.links.add(new String[]{l.optString("label"), String.valueOf(l.getInt("to")), null});
                }
            }
        }
        // The way to each screen, and the titles links point at.
        for (Entry e : r.entries) {
            List<String> up = new ArrayList<>();
            Entry p = byId.get(e.parent);
            for (int guard = 0; p != null && guard < 100; guard++) {
                up.add(0, p.title);
                p = byId.get(p.parent);
            }
            e.path.addAll(up);
            for (String[] l : e.links) {
                Entry t = byId.get(Integer.parseInt(l[1]));
                l[2] = t == null ? "" : t.title;
            }
        }
        return r;
    }

    private static String afterSlash(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String iso(long millis) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
        return f.format(new Date(millis));
    }

    private static void stat(StringBuilder h, int n, String label, String tone) {
        h.append("<div class=\"stat ").append(tone).append("\"><b>").append(n)
                .append("</b><span>").append(esc(label)).append("</span></div>");
    }

    private void card(StringBuilder h, Entry e, File thumbDir) {
        h.append("<a class=\"card\" href=\"#s").append(e.id).append("\">");
        thumb(h, e, thumbDir, false);
        h.append("<div><div class=\"title\">").append(esc(e.title)).append(' ');
        badges(h, e);
        h.append("</div><p>").append(esc(explain(e))).append("</p>");
        if (!e.path.isEmpty()) {
            h.append("<p class=\"meta\">How to get there: ").append(esc(route(e))).append("</p>");
        }
        h.append("</div></a>");
    }

    private void row(StringBuilder h, Entry e, File thumbDir) {
        String flag = e.outcome.needsLook() ? "look" : e.outcome == Outcome.SAVED ? "ok" : "other";
        h.append("<div class=\"row\" id=\"s").append(e.id).append("\" data-f=\"").append(flag)
                .append("\" style=\"--d:").append(e.depth).append("\">");
        thumb(h, e, thumbDir, true);
        h.append("<div class=\"info\"><div class=\"title\">").append(esc(e.title)).append(' ');
        badges(h, e);
        h.append("</div><div class=\"meta\">");
        if (e.depth == 0) h.append("Top of the app");
        else if (isEmpty(e.via)) h.append("Opened with an unlabelled button");
        else h.append("Opened with “").append(esc(e.via)).append("”");
        if (e.shot != null) {
            h.append(" · <span class=\"file\">").append(esc(e.folder + "/" + e.shot)).append("</span>");
        }
        if (e.fullShot != null) {
            h.append(" · <span class=\"file\">full page: ").append(esc(e.fullShot)).append("</span>");
        }
        if (e.clip != null) {
            h.append(" · <span class=\"file\">clip: ").append(esc(e.clip)).append("</span>");
        }
        h.append("</div>");
        if (e.outcome.needsLook() || e.outcome == Outcome.DUPLICATE) {
            h.append("<div class=\"note\">").append(esc(explain(e))).append("</div>");
        }
        if (!e.links.isEmpty()) {
            h.append("<div class=\"links\">Also leads to: ");
            for (int i = 0; i < e.links.size(); i++) {
                String[] l = e.links.get(i);
                if (i > 0) h.append(", ");
                h.append("<a href=\"#s").append(l[1]).append("\" title=\"Tap “")
                        .append(esc(l[0])).append("”\">").append(esc(l[2])).append("</a>");
            }
            h.append("</div>");
        }
        if (!e.inPlace.isEmpty()) {
            h.append("<div class=\"links\">Changes in place: ")
                    .append(esc(android.text.TextUtils.join(", ", e.inPlace))).append("</div>");
        }
        h.append("</div></div>");
    }

    private static void badges(StringBuilder h, Entry e) {
        if (e.outcome.label != null) {
            h.append("<span class=\"badge ").append(e.outcome.tone).append("\">")
                    .append(esc(e.outcome.label)).append("</span>");
        }
        if (e.auth) h.append("<span class=\"badge info\">Sign-in</span>");
    }

    private static String explain(Entry e) {
        if (e.outcome == Outcome.LOAD_ERROR && e.note != null) {
            return "The screen said “" + e.note + "”, so its content didn't load.";
        }
        if (e.outcome == Outcome.OFFLINE && e.note != null) {
            return e.outcome.explanation + " The screen said “" + e.note + "”.";
        }
        if (e.outcome == Outcome.DUPLICATE && e.sameAs != null) {
            return "Looked identical to “" + e.sameAs + "”, so it wasn't saved again.";
        }
        return e.outcome.explanation != null ? e.outcome.explanation : "";
    }

    private static String route(Entry e) {
        StringBuilder b = new StringBuilder();
        for (String p : e.path) b.append(p).append(" › ");
        if (e.path.isEmpty()) b.append(e.title);
        else b.append(isEmpty(e.via) ? "tap an unlabelled button" : "tap “" + e.via + "”");
        return b.toString();
    }

    private static boolean isEmpty(String s) { return s == null || s.trim().isEmpty(); }

    /** Embeds the thumbnail once, in the screen's tree row; elsewhere it's borrowed by id. */
    private void thumb(StringBuilder h, Entry e, File thumbDir, boolean embed) {
        String data = e.thumb == null || !embed ? null : dataUri(new File(thumbDir, e.thumb));
        if (e.thumb == null || (embed && data == null)) {
            h.append("<div class=\"thumb none\">No image</div>");
            return;
        }
        h.append("<img class=\"thumb\" alt=\"\" data-id=\"").append(e.id).append('"');
        if (embed) h.append(" src=\"").append(data).append('"');
        else h.append(" data-for=\"").append(e.id).append('"');
        h.append('>');
    }

    private static String dataUri(File f) {
        if (!f.isFile()) return null;
        byte[] bytes = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < bytes.length) {
                int n = in.read(bytes, off, bytes.length - off);
                if (n < 0) return null;
                off += n;
            }
        } catch (IOException e) {
            return null;
        }
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    private static String when(long millis) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(millis));
    }

    private static String duration(long millis) {
        long s = Math.max(0, millis / 1000);
        if (s < 60) return s + " s";
        long m = s / 60;
        if (m < 60) return String.format(Locale.US, "%d min %02d s", m, s % 60);
        return String.format(Locale.US, "%d h %02d min", m / 60, m % 60);
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '&': b.append("&amp;"); break;
                case '"': b.append("&quot;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private static final String CSS =
            // The app's design tokens (res/values/colors.xml, docs/DESIGN.md), text colours darkened
            // where a tint sits behind them so they stay readable.
            ":root{--bg:#f4f5f8;--card:#fff;--ink:#17181c;--mute:#646a76;--line:#e6e8ee;"
            + "--ok:#1a7f56;--warn:#a85a10;--warnbg:#fff0e2;--bad:#c4313d;--badbg:#fde8ea;"
            + "--info:#3461f5;--infobg:#e9efff;--skipbg:#eff1f5}"
            + "@media(prefers-color-scheme:dark){:root{--bg:#0f1013;--card:#1a1b20;--ink:#f2f3f5;"
            + "--mute:#9ca2ae;--line:#2b2d34;--ok:#3dd68c;--warn:#ffa552;--warnbg:#3a2814;--bad:#f0646c;"
            + "--badbg:#3a1c20;--info:#7090ff;--infobg:#1e2646;--skipbg:#23252b}}"
            + "*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--ink);"
            + "font:15px/1.45 system-ui,-apple-system,'Segoe UI',Roboto,sans-serif}"
            + "main{max-width:1000px;margin:0 auto;padding:32px 16px 64px}"
            + "h1{font-size:32px;letter-spacing:-.02em;margin:2px 0 4px}h2{font-size:19px;margin:36px 0 4px}"
            + ".kicker{margin:0;color:var(--mute);font-size:12px;letter-spacing:.06em;text-transform:uppercase}"
            + ".sub,.lead,.where{color:var(--mute);margin:0 0 4px}.end{margin:6px 0 0}"
            + ".stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(140px,1fr));gap:10px;margin:20px 0 10px}"
            + ".stat{background:var(--card);border:1px solid var(--line);border-radius:16px;padding:12px 14px}"
            + ".stat b{display:block;font-size:26px}.stat span{color:var(--mute);font-size:13px}"
            + ".stat.warn{border-color:var(--warn);background:var(--warnbg)}.stat.warn b{color:var(--warn)}"
            + ".count{font-size:13px;background:var(--warnbg);color:var(--warn);border-radius:20px;"
            + "padding:1px 9px;vertical-align:middle}"
            + ".cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(300px,1fr));gap:10px;margin-top:12px}"
            + ".card{display:flex;gap:12px;background:var(--card);border:1px solid var(--line);border-radius:16px;"
            + "padding:10px;color:inherit;text-decoration:none}.card:hover{border-color:var(--mute)}"
            + ".card p{margin:4px 0 0;font-size:13.5px}.card .thumb{width:72px;height:150px}"
            + ".title{font-weight:600;overflow-wrap:anywhere}.meta{color:var(--mute);font-size:13px}"
            + ".file{font-family:ui-monospace,Consolas,monospace;font-size:12px;overflow-wrap:anywhere}"
            + ".badge{display:inline-block;font-size:11.5px;font-weight:600;border-radius:20px;padding:1px 8px;"
            + "margin:0 4px 0 0;vertical-align:1px}.badge.warn{background:var(--warnbg);color:var(--warn)}"
            + ".badge.bad{background:var(--badbg);color:var(--bad)}.badge.info{background:var(--infobg);color:var(--info)}"
            + ".badge.skip{background:var(--skipbg);color:var(--mute)}"
            + ".filters{display:flex;gap:6px;margin:12px 0}.filters button{font:inherit;font-size:13px;"
            + "border:1px solid var(--line);background:var(--card);color:var(--ink);border-radius:20px;"
            + "padding:4px 12px;cursor:pointer}.filters button.on{background:var(--ink);color:var(--bg);border-color:var(--ink)}"
            + ".tree{background:var(--card);border:1px solid var(--line);border-radius:16px;overflow:hidden}"
            + ".row{display:flex;gap:12px;padding:10px 12px 10px calc(12px + var(--d)*22px);"
            + "border-top:1px solid var(--line);position:relative}.row:first-child{border-top:0}"
            + ".row:target{background:var(--infobg)}"
            + ".row::before{content:'';position:absolute;left:calc(var(--d)*22px);top:0;bottom:0;"
            + "border-left:2px solid var(--line)}.row[style='--d:0']::before{display:none}"
            + ".info{min-width:0}.note{font-size:13px;margin-top:3px}.links{font-size:13px;color:var(--mute);margin-top:3px}"
            + ".links a{color:var(--info)}"
            + ".thumb{flex:none;width:52px;height:108px;object-fit:cover;object-position:top;border-radius:6px;"
            + "border:1px solid var(--line);background:var(--skipbg);cursor:zoom-in}"
            + ".thumb.none{display:flex;align-items:center;justify-content:center;text-align:center;"
            + "font-size:10px;color:var(--mute);cursor:default}"
            + ".legend dl{display:grid;grid-template-columns:max-content 1fr;gap:8px 14px;margin:12px 0}"
            + ".legend dd{margin:0;color:var(--mute);font-size:14px}"
            + "#box{position:fixed;inset:0;background:rgba(0,0,0,.82);display:flex;flex-direction:column;"
            + "align-items:center;justify-content:center;padding:16px;cursor:zoom-out}"
            + "#box[hidden]{display:none}#box img{max-height:88vh;max-width:100%;border-radius:10px}"
            + ".flow{position:relative;background:var(--card);border:1px solid var(--line);border-radius:16px;overflow:hidden;margin-top:12px}"
            + ".tools{display:flex;flex-wrap:wrap;gap:6px;align-items:center;padding:8px;border-bottom:1px solid var(--line)}"
            + ".tools .grow{flex:1}.tools button,.tools input{font:inherit;font-size:13px;height:32px;border:1px solid var(--line);"
            + "background:var(--card);color:var(--ink);border-radius:8px;padding:0 10px;cursor:pointer}"
            + ".tools input{cursor:text;min-width:170px}.seg{display:flex}.seg button{border-radius:0}.seg button:first-child{border-radius:8px 0 0 8px}"
            + ".seg button:last-child{border-radius:0 8px 8px 0;margin-left:-1px}.seg button.on{background:var(--ink);color:var(--bg);border-color:var(--ink)}"
            + "#flow{display:block;width:100%;height:72vh;touch-action:none;cursor:grab;background:"
            + "radial-gradient(circle,var(--line) 1px,transparent 1px) 0 0/22px 22px}#flow.drag{cursor:grabbing}"
            + ".fn{cursor:pointer}.fn .card{fill:var(--card);stroke:var(--line);stroke-width:1.5}"
            + ".fn:hover .card{stroke:var(--mute)}.fn.sel .card{stroke:var(--info);stroke-width:3.5}"
            + ".fn.to .card{stroke:var(--info);stroke-width:2;stroke-dasharray:5 3}.fn.path .card{stroke:var(--info);stroke-width:2}"
            + ".fn.hit .card{fill:var(--warnbg)}.fn text{fill:var(--ink)}.fn .name{font-size:13px;font-weight:600}"
            + ".fn .mid{text-anchor:middle;font-size:11px}.fn .none{text-anchor:middle;font-size:10px;fill:var(--mute)}"
            + ".dot.warn{fill:var(--warn)}.dot.bad{fill:var(--bad)}"
            + ".tog circle{fill:var(--card);stroke:var(--mute);stroke-width:1.5}.tog text{text-anchor:middle;font-size:14px;font-weight:700;fill:var(--mute)}"
            + ".tog:hover circle{stroke:var(--info)}.more{font-size:11px;fill:var(--mute)}"
            + ".te{fill:none;stroke:var(--mute);stroke-width:1.5;opacity:.5}.te.on{stroke:var(--info);opacity:1;stroke-width:2.5}"
            + ".xe{fill:none;stroke:var(--info);stroke-width:2;stroke-dasharray:6 4}#ah path{fill:var(--info)}"
            + ".pick{position:absolute;right:10px;top:58px;width:min(400px,calc(100% - 20px));display:flex;gap:12px;background:var(--card);"
            + "border:1px solid var(--line);border-radius:16px;padding:10px 12px;font-size:13.5px;box-shadow:0 6px 24px rgba(0,0,0,.16)}"
            + ".pick[hidden]{display:none}.pick img{width:64px;height:136px;object-fit:cover;object-position:top;border-radius:6px;border:1px solid var(--line)}"
            + ".pick a{color:var(--info)}.pick .crumbs{font-size:12px;color:var(--mute)}.pick .k{color:var(--mute);font-size:12.5px}"
            + ".pick .leads{margin-top:4px}.pick .acts{margin-top:8px;display:flex;flex-wrap:wrap;gap:14px}"
            + ".flowfoot{position:absolute;left:10px;bottom:8px;font-size:12px;color:var(--mute);pointer-events:none}"
            + ".onmap{font-size:12px;color:var(--info);margin-left:6px}"
            + "#box .boxin{display:flex;gap:18px;align-items:flex-start;max-width:100%;max-height:92vh;cursor:default}"
            + "#box .shot{position:relative;flex:none}#box .shot img{display:block;max-height:88vh;max-width:min(420px,90vw);border-radius:10px}"
            + ".marks{position:absolute;inset:0;width:100%;height:100%}.marks rect{fill:rgba(40,86,182,.12);stroke:#2856b6;stroke-width:5}"
            + ".marks rect.same{stroke:#888;fill:rgba(128,128,128,.12)}.marks rect.untried{stroke-dasharray:14 10}"
            + ".marks rect.hi{fill:rgba(255,200,0,.35);stroke:#e0a800;stroke-width:8}"
            + ".marks circle{fill:#2856b6}.marks circle.same{fill:#777}.marks text{fill:#fff;font:bold 46px system-ui,sans-serif;text-anchor:middle}"
            + ".key{background:var(--card);color:var(--ink);border-radius:16px;padding:14px 16px;max-height:88vh;overflow:auto;width:340px}"
            + ".key h3{margin:0 0 2px;font-size:17px}.key ol{margin:10px 0 0;padding-left:26px;font-size:13.5px}"
            + ".key li{margin:4px 0;cursor:default}.key li.hi{background:var(--warnbg)}.key a{color:var(--info)}"
            + ".key .k{color:var(--mute)}"
            + "@media(max-width:760px){#box .boxin{flex-direction:column;overflow:auto}.key{width:auto}}"
            + "@media(max-width:560px){.row{padding-left:calc(10px + var(--d)*12px)}"
            + ".row::before{left:calc(var(--d)*12px)}h1{font-size:24px}}";

    private static final String JS = String.join("\n",
            "(function(){",
            "var data=JSON.parse(document.getElementById('data').textContent);",
            "var byId={};data.screens.forEach(function(s){byId[s.id]=s});",
            "function src(id){var i=document.querySelector('#s'+id+' img.thumb');return i?i.getAttribute('src'):null}",
            "document.querySelectorAll('img[data-for]').forEach(function(i){var u=src(i.dataset.for);if(u)i.src=u});",
            "document.querySelectorAll('image[data-for]').forEach(function(i){var u=src(i.dataset.for);if(u)i.setAttribute('href',u)});",
            // filters
            "document.querySelectorAll('.filters button').forEach(function(b){b.onclick=function(){",
            " document.querySelectorAll('.filters button').forEach(function(x){x.classList.toggle('on',x===b)});",
            " var f=b.dataset.f;document.querySelectorAll('.row').forEach(function(r){r.hidden=!(f==='all'||r.dataset.f===f)})}});",
            // lightbox with numbered elements
            "var box=document.getElementById('box'),marks=box.querySelector('.marks'),ns='http://www.w3.org/2000/svg';",
            "function el(t,a){var e=document.createElementNS(ns,t);for(var k in a)e.setAttribute(k,a[k]);return e}",
            "function esc(t){var d=document.createElement('div');d.textContent=t;return d.innerHTML}",
            "function go(id){box.hidden=true;location.hash='s'+id}",
            "function openBox(id){var s=byId[id],u=src(id);if(!s||!u)return;",
            " box.querySelector('img').src=u;box.querySelector('h3').textContent=s.title;",
            " var els=s.elements||[];box.querySelector('.meta').textContent=els.length?els.length+' tappable element'+(els.length>1?'s':'')+'. Numbers match the list.':'Nothing tappable was found on this screen.';",
            " marks.innerHTML='';marks.setAttribute('viewBox','0 0 '+(s.width||1080)+' '+(s.height||2400));marks.setAttribute('preserveAspectRatio','none');",
            " var ol=box.querySelector('ol');ol.innerHTML='';",
            " els.forEach(function(e){var b=e.bounds,c=e.leadsTo!=null?'':e.changesInPlace?'same':'same untried';",
            "  var r=el('rect',{x:b[0],y:b[1],width:b[2]-b[0],height:b[3]-b[1],rx:12,'class':c});marks.appendChild(r);",
            "  var cx=Math.max(40,b[0]+40),cy=Math.max(40,b[1]+40);marks.appendChild(el('circle',{cx:cx,cy:cy,r:38,'class':c.split(' ')[0]}));",
            "  var t=el('text',{x:cx,y:cy+16});t.textContent=e.n;marks.appendChild(t);",
            "  var li=document.createElement('li'),what;",
            "  if(e.leadsTo!=null)what='opens <a href=\"#s'+e.leadsTo+'\" data-go=\"'+e.leadsTo+'\">'+esc(e.leadsToTitle||'a screen')+'</a>';",
            "  else if(e.changesInPlace)what='<span class=k>changes this screen</span>';",
            "  else what='<span class=k>'+(e.tried?'led nowhere new':'not tried')+'</span>';",
            "  li.innerHTML='<b>'+esc(e.label||'(unlabelled '+e.kind+')')+'</b> · '+what;",
            "  li.onmouseenter=function(){r.classList.add('hi');li.classList.add('hi')};li.onmouseleave=function(){r.classList.remove('hi');li.classList.remove('hi')};",
            "  ol.appendChild(li)});",
            " box.hidden=false}",
            "box.onclick=function(ev){var a=ev.target.closest('a[data-go]');if(a){ev.preventDefault();go(a.dataset.go);return}",
            " if(!ev.target.closest('.boxin'))box.hidden=true};",
            "document.addEventListener('keydown',function(e){if(e.key==='Escape')box.hidden=true});",
            "document.querySelectorAll('img.thumb').forEach(function(i){i.onclick=function(ev){ev.preventDefault();openBox(+i.dataset.id)}});",
            // flow map
            "var svg=document.getElementById('flow');if(!svg)return;",
            "var vp=document.getElementById('vp'),wrap=svg.parentNode,pick=wrap.querySelector('.pick'),foot=document.getElementById('flowfoot');",
            "var kids={},tops=[],outs={};",
            "data.screens.forEach(function(sc){var p=sc.parent;if(p==null||!byId[p])tops.push(sc);else(kids[p]=kids[p]||[]).push(sc)});",
            "data.screens.forEach(function(sc){var o={};(sc.elements||[]).forEach(function(e){if(e.leadsTo!=null&&e.leadsTo!==sc.id)o[e.leadsTo]=e.label||'(unlabelled)'});",
            " (sc.alsoLeadsTo||[]).forEach(function(l){if(!(l.to in o))o[l.to]=l.label});outs[sc.id]=o});",
            "var HUES=[212,150,28,280,350,188,95,45,320,250],sec={},nsec=0;",
            "function paint(sc,c){sec[sc.id]=c;(kids[sc.id]||[]).forEach(function(k){paint(k,c)})}",
            "tops.forEach(function(t){var ks=kids[t.id]||[];sec[t.id]=-1;if(!ks.length)sec[t.id]=nsec++%HUES.length;ks.forEach(function(k){paint(k,nsec++%HUES.length)})});",
            "function hue(id){return sec[id]<0?null:HUES[sec[id]]}",
            "var maxDepth=0;data.screens.forEach(function(sc){if(sc.depth>maxDepth)maxDepth=sc.depth});",
            "foot.textContent=data.screens.length+' screens · '+tops.length+(tops.length>1?' starting points':' starting point')+' · '+(maxDepth+1)+' levels deep';",
            "var view='tree',collapsed={},sel=null,hits={},pos={},LW=0,LH=0,s=1,tx=0,ty=0;",
            "var V={tree:{w:210,h:38,col:262,row:46},thumbs:{w:104,h:214,col:126,row:300}};",
            "function count(id){var n=0;(kids[id]||[]).forEach(function(k){n+=1+count(k.id)});return n}",
            "function layout(){pos={};var g=V[view],next=0;",
            " function place(sc,d){var ks=collapsed[sc.id]?[]:(kids[sc.id]||[]),slot;",
            "  if(!ks.length)slot=next++;else{var a=null,b=0;ks.forEach(function(k){var v=place(k,d+1);if(a===null)a=v;b=v});slot=(a+b)/2}",
            "  pos[sc.id]=view==='tree'?{x:d*g.col,y:slot*g.row}:{x:slot*g.col,y:d*g.row};return slot}",
            " tops.forEach(function(t){place(t,0);next+=.5});",
            " LW=0;LH=0;for(var k in pos){LW=Math.max(LW,pos[k].x+g.w);LH=Math.max(LH,pos[k].y+g.h)}}",
            "function shown(id){while(id!=null&&!pos[id]){var sc=byId[id];id=sc?sc.parent:null}return id}",
            "function clip(t,n){t=t||'';return t.length>n?t.slice(0,n-1)+'…':t}",
            "function render(){layout();var g=V[view],out=[],k,p,a,b;",
            " data.screens.forEach(function(sc){if(!pos[sc.id]||sc.parent==null||!pos[sc.parent])return;a=pos[sc.parent];b=pos[sc.id];",
            "  var on=sel!=null&&(sc.parent===sel||onPath[sc.id])?' on':'';",
            "  if(view==='tree'){var x1=a.x+g.w,y1=a.y+g.h/2,x2=b.x,y2=b.y+g.h/2,xm=x1+(g.col-g.w)/2;",
            "   out.push('<path class=\"te'+on+'\" d=\"M'+x1+','+y1+'H'+xm+'V'+y2+'H'+x2+'\"/>')}",
            "  else{var X1=a.x+g.w/2,Y1=a.y+g.h,X2=b.x+g.w/2,Y2=b.y,m=(Y1+Y2)/2;",
            "   out.push('<path class=\"te'+on+'\" d=\"M'+X1+','+Y1+'C'+X1+','+m+' '+X2+','+m+' '+X2+','+Y2+'\"/>')}});",
            " if(sel!=null&&pos[sel]){var A=pos[sel];Object.keys(outs[sel]).forEach(function(t){var T=shown(+t);if(T==null||T===sel||byId[t].parent===sel)return;var B=pos[T];",
            "  var x1=A.x+g.w/2,y1=A.y+g.h/2,x2=B.x+g.w/2,y2=B.y+g.h/2,bend=Math.max(60,Math.abs(x2-x1)/3+Math.abs(y2-y1)/6);",
            "  var cx=(x1+x2)/2+(view==='tree'?bend:0),cy=(y1+y2)/2-(view==='tree'?0:bend);",
            "  out.push('<path class=\"xe\" d=\"M'+x1+','+y1+'Q'+cx+','+cy+' '+x2+','+y2+'\" marker-end=\"url(#ah)\"/>')})}",
            " data.screens.forEach(function(sc){var P=pos[sc.id];if(!P)return;var h=hue(sc.id),cls='fn';",
            "  if(sc.id===sel)cls+=' sel';if(sel!=null&&outs[sel][sc.id]!=null)cls+=' to';if(hits[sc.id])cls+=' hit';if(onPath[sc.id]&&sc.id!==sel)cls+=' path';",
            "  var warn=sc.outcomeLabel&&/warn|bad/.test(tone(sc))?tone(sc):'';",
            "  out.push('<g class=\"'+cls+'\" data-id=\"'+sc.id+'\" transform=\"translate('+P.x+','+P.y+')\"><title>'+esc(sc.title)+'</title>');",
            "  out.push('<rect class=\"card\" width=\"'+g.w+'\" height=\"'+g.h+'\" rx=\"9\"/>');",
            "  if(view==='tree'){out.push('<rect class=\"stripe\" width=\"6\" height=\"'+g.h+'\" rx=\"3\" style=\"fill:'+(h==null?'var(--mute)':'hsl('+h+',62%,50%)')+'\"/>');",
            "   out.push('<text class=\"name\" x=\"16\" y=\"'+(g.h/2+5)+'\">'+esc(clip(sc.title,24))+'</text>')}",
            "  else{var u=src(sc.id);out.push(u?'<image href=\"'+u+'\" x=\"4\" y=\"4\" width=\"'+(g.w-8)+'\" height=\"166\" preserveAspectRatio=\"xMidYMin slice\"/>':'<text class=\"none\" x=\"'+g.w/2+'\" y=\"90\">No image</text>');",
            "   out.push('<rect class=\"stripe\" y=\"'+(g.h-6)+'\" width=\"'+g.w+'\" height=\"6\" style=\"fill:'+(h==null?'var(--mute)':'hsl('+h+',62%,50%)')+'\"/>');",
            "   out.push('<text class=\"name mid\" x=\"'+g.w/2+'\" y=\"190\">'+esc(clip(sc.title,15))+'</text>')}",
            "  if(warn)out.push('<circle class=\"dot '+warn+'\" cx=\"'+(g.w-11)+'\" cy=\"11\" r=\"5\"/>');",
            "  var n=(kids[sc.id]||[]).length;if(n){var c=!!collapsed[sc.id],ox=view==='tree'?g.w:g.w/2,oy=view==='tree'?g.h/2:g.h;",
            "   out.push('<g class=\"tog\" data-t=\"'+sc.id+'\" transform=\"translate('+ox+','+oy+')\"><circle r=\"10\"/><text y=\"4\">'+(c?'+':'−')+'</text></g>');",
            "   if(c)out.push('<text class=\"more\" x=\"'+(view==='tree'?g.w+16:g.w/2+14)+'\" y=\"'+(view==='tree'?g.h/2+4:g.h+16)+'\">'+count(sc.id)+' more</text>')}",
            "  out.push('</g>')});",
            " vp.innerHTML=out.join('');apply()}",
            "function tone(sc){return sc.outcome==='blank'||sc.outcome==='not_captured'?'bad':/offline|load_error|still_loading|no_text/.test(sc.outcome)?'warn':''}",
            "var onPath={};",
            "function setPath(id){onPath={};while(id!=null){onPath[id]=1;var sc=byId[id];id=sc?sc.parent:null}}",
            "function apply(){vp.setAttribute('transform','translate('+tx+','+ty+') scale('+s+')')}",
            "function area(){return svg.getBoundingClientRect()}",
            "function fit(){var r=area();s=Math.min((r.width-40)/LW,(r.height-40)/LH,1.2);tx=(r.width-LW*s)/2;ty=(r.height-LH*s)/2;apply()}",
            "function start(){var r=area();fit();if(s<.5){s=Math.min(1,Math.max(.5,(r.width-40)/LW));tx=20;ty=20;if(LW*s<r.width)tx=(r.width-LW*s)/2;apply()}}",
            "function center(id){var P=pos[id];if(!P)return;var g=V[view],r=area();if(s<.7)s=.9;tx=r.width/2-(P.x+g.w/2)*s;ty=r.height/2-(P.y+g.h/2)*s;apply()}",
            "function zoom(f,px,py){var r=area();if(px==null){px=r.width/2;py=r.height/2}var n=Math.max(.08,Math.min(3,s*f));tx=px-(px-tx)*n/s;ty=py-(py-ty)*n/s;s=n;apply()}",
            "function reveal(id){var p=byId[id]?byId[id].parent:null;while(p!=null){delete collapsed[p];p=byId[p]?byId[p].parent:null}}",
            "function select(id,go){sel=id;if(id==null){onPath={};pick.hidden=true;render();return}reveal(id);setPath(id);render();if(go)center(id);",
            " var sc=byId[id],trail=[],p=sc.parent;while(p!=null&&byId[p]){trail.unshift(p);p=byId[p].parent}",
            " var to=Object.keys(outs[id]).map(function(k){return '<a href=\"#\" data-sel=\"'+k+'\">'+esc(byId[k]?byId[k].title:'?')+'</a>'});",
            " var u=src(id);",
            " pick.innerHTML=(u?'<img src=\"'+u+'\" alt=\"\">':'')+'<div><div class=\"crumbs\">'+trail.map(function(t){return '<a href=\"#\" data-sel=\"'+t+'\">'+esc(byId[t].title)+'</a>'}).join(' › ')+(trail.length?' ›':'')+'</div>'+",
            "  '<b>'+esc(sc.title)+'</b>'+(sc.openedWith?' <span class=\"k\">opened with “'+esc(sc.openedWith)+'”</span>':'')+(sc.outcomeLabel?' <span class=\"badge '+(tone(sc)||'skip')+'\">'+esc(sc.outcomeLabel)+'</span>':'')+",
            "  '<div class=\"leads\">'+(to.length?'Leads to: '+to.join(', '):'Leads to no other screen.')+'</div>'+",
            "  '<div class=\"acts\">'+(u?'<a href=\"#\" data-shot=\"'+id+'\">Screenshot with its tap targets</a>':'')+'<a href=\"#s'+id+'\">Details</a><a href=\"#\" data-sel=\"\">Close</a></div></div>';pick.hidden=false}",
            "pick.addEventListener('click',function(e){var a=e.target.closest('a');if(!a)return;if(a.dataset.sel!=null){e.preventDefault();select(a.dataset.sel===''?null:+a.dataset.sel,true)}",
            " else if(a.dataset.shot){e.preventDefault();openBox(+a.dataset.shot)}});",
            "var ptrs={},down=null,moved=false,pinch=null;",
            "svg.addEventListener('pointerdown',function(e){ptrs[e.pointerId]={x:e.clientX,y:e.clientY};svg.setPointerCapture(e.pointerId);",
            " var ids=Object.keys(ptrs);if(ids.length===2){var a=ptrs[ids[0]],b=ptrs[ids[1]];pinch={d:Math.hypot(a.x-b.x,a.y-b.y),s:s};down=null;return}",
            " down={x:e.clientX,y:e.clientY,tx:tx,ty:ty};moved=false});",
            "svg.addEventListener('pointermove',function(e){if(!ptrs[e.pointerId])return;ptrs[e.pointerId]={x:e.clientX,y:e.clientY};var ids=Object.keys(ptrs);",
            " if(pinch&&ids.length===2){var a=ptrs[ids[0]],b=ptrs[ids[1]],r=area();zoom(pinch.s*Math.hypot(a.x-b.x,a.y-b.y)/pinch.d/s,(a.x+b.x)/2-r.left,(a.y+b.y)/2-r.top);return}",
            " if(!down)return;var dx=e.clientX-down.x,dy=e.clientY-down.y;if(Math.abs(dx)+Math.abs(dy)>5){moved=true;svg.classList.add('drag')}if(moved){tx=down.tx+dx;ty=down.ty+dy;apply()}});",
            "function up(e){delete ptrs[e.pointerId];svg.classList.remove('drag');if(pinch){if(Object.keys(ptrs).length<2)pinch=null;return}var was=down;down=null;if(!was||moved)return;",
            " var hit=document.elementFromPoint(e.clientX,e.clientY),t=hit&&hit.closest('.tog');",
            " if(t){var id=+t.dataset.t;collapsed[id]=!collapsed[id];render();return}var n=hit&&hit.closest('.fn');select(n?+n.dataset.id:null,false)}",
            "svg.addEventListener('pointerup',up);svg.addEventListener('pointercancel',up);",
            "svg.addEventListener('wheel',function(e){if(!e.ctrlKey&&!e.metaKey)return;e.preventDefault();var r=area();zoom(Math.pow(1.004,-e.deltaY),e.clientX-r.left,e.clientY-r.top)},{passive:false});",
            "wrap.querySelectorAll('[data-z]').forEach(function(b){b.onclick=function(){b.dataset.z==='fit'?fit():zoom(b.dataset.z==='in'?1.3:1/1.3)}});",
            "wrap.querySelectorAll('[data-v]').forEach(function(b){b.onclick=function(){view=b.dataset.v;wrap.querySelectorAll('[data-v]').forEach(function(x){x.classList.toggle('on',x===b)});render();sel!=null&&pos[sel]?center(sel):start()}});",
            "wrap.querySelector('[data-a=expand]').onclick=function(){collapsed={};render();fit()};",
            "wrap.querySelector('[data-a=collapse]').onclick=function(){collapsed={};data.screens.forEach(function(sc){if(sc.depth>=1&&kids[sc.id])collapsed[sc.id]=1});render();fit()};",
            "var find=document.getElementById('find'),found=[],fi=0;",
            "find.addEventListener('input',function(){var q=find.value.trim().toLowerCase();hits={};found=[];fi=0;",
            " if(q)data.screens.forEach(function(sc){if((sc.title||'').toLowerCase().indexOf(q)>=0||(sc.openedWith||'').toLowerCase().indexOf(q)>=0){hits[sc.id]=1;found.push(sc.id);reveal(sc.id)}});",
            " if(found.length)select(found[0],true);else render()});",
            "find.addEventListener('keydown',function(e){if(e.key==='Enter'&&found.length){fi=(fi+1)%found.length;select(found[fi],true)}});",
            "document.querySelectorAll('.row .title').forEach(function(t){var r=t.closest('.row');var b=document.createElement('a');b.href='#flow';b.className='onmap';b.textContent='Show on map';",
            " b.onclick=function(e){e.preventDefault();wrap.scrollIntoView({behavior:'smooth',block:'center'});select(+r.id.slice(1),true)};t.parentNode.appendChild(b)});",
            "render();start();window.addEventListener('resize',function(){apply()});",
            "})();");
}
