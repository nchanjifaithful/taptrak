package com.taptrak;

import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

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
        String thumb;
        Outcome outcome;
        String note;
        String sameAs;
        boolean auth;
        final List<String[]> links = new ArrayList<>();   // {label, target id, target title}
        final List<String> inPlace = new ArrayList<>();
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

        h.append("<div id=\"box\" hidden><img alt=\"\"><p></p></div>");
        h.append("<script>").append(JS).append("</script></main></body></html>");
        return h.toString();
    }

    private static void stat(StringBuilder h, int n, String label, String tone) {
        h.append("<div class=\"stat ").append(tone).append("\"><b>").append(n)
                .append("</b><span>").append(esc(label)).append("</span></div>");
    }

    private void card(StringBuilder h, Entry e, File thumbDir) {
        h.append("<a class=\"card\" href=\"#s").append(e.id).append("\">");
        thumb(h, e, thumbDir);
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
        thumb(h, e, thumbDir);
        h.append("<div class=\"info\"><div class=\"title\">").append(esc(e.title)).append(' ');
        badges(h, e);
        h.append("</div><div class=\"meta\">");
        if (e.depth == 0) h.append("Top of the app");
        else if (isEmpty(e.via)) h.append("Opened with an unlabelled button");
        else h.append("Opened with “").append(esc(e.via)).append("”");
        if (e.shot != null) {
            h.append(" · <span class=\"file\">").append(esc(e.folder + "/" + e.shot)).append("</span>");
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

    private void thumb(StringBuilder h, Entry e, File thumbDir) {
        String data = e.thumb == null ? null : dataUri(new File(thumbDir, e.thumb));
        if (data == null) {
            h.append("<div class=\"thumb none\">No image</div>");
            return;
        }
        h.append("<img class=\"thumb\" loading=\"lazy\" alt=\"\" src=\"").append(data)
                .append("\" data-cap=\"").append(esc(e.title)).append("\">");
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
            ":root{--bg:#f6f7f9;--card:#fff;--ink:#16181d;--mute:#5d6470;--line:#e3e6eb;"
            + "--ok:#1f7a4d;--warn:#9a5b00;--warnbg:#fff4e0;--bad:#b3261e;--badbg:#fdecea;"
            + "--info:#2856b6;--infobg:#e8effc;--skipbg:#eef0f3}"
            + "@media(prefers-color-scheme:dark){:root{--bg:#121417;--card:#1b1e23;--ink:#e8eaed;"
            + "--mute:#9aa1ac;--line:#2c3037;--ok:#5cc495;--warn:#f0b057;--warnbg:#3a2c14;--bad:#f28b82;"
            + "--badbg:#3c1f1d;--info:#8ab4f8;--infobg:#1d2a44;--skipbg:#262a30}}"
            + "*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--ink);"
            + "font:15px/1.45 system-ui,-apple-system,'Segoe UI',Roboto,sans-serif}"
            + "main{max-width:1000px;margin:0 auto;padding:24px 16px 64px}"
            + "h1{font-size:28px;margin:2px 0 4px}h2{font-size:19px;margin:36px 0 4px}"
            + ".kicker{margin:0;color:var(--mute);font-size:12px;letter-spacing:.06em;text-transform:uppercase}"
            + ".sub,.lead,.where{color:var(--mute);margin:0 0 4px}.end{margin:6px 0 0}"
            + ".stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(140px,1fr));gap:10px;margin:20px 0 10px}"
            + ".stat{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:12px 14px}"
            + ".stat b{display:block;font-size:26px}.stat span{color:var(--mute);font-size:13px}"
            + ".stat.warn{border-color:var(--warn);background:var(--warnbg)}.stat.warn b{color:var(--warn)}"
            + ".count{font-size:13px;background:var(--warnbg);color:var(--warn);border-radius:20px;"
            + "padding:1px 9px;vertical-align:middle}"
            + ".cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(300px,1fr));gap:10px;margin-top:12px}"
            + ".card{display:flex;gap:12px;background:var(--card);border:1px solid var(--line);border-radius:12px;"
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
            + ".tree{background:var(--card);border:1px solid var(--line);border-radius:12px;overflow:hidden}"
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
            + "#box p{color:#fff;margin:10px 0 0}"
            + "@media(max-width:560px){.row{padding-left:calc(10px + var(--d)*12px)}"
            + ".row::before{left:calc(var(--d)*12px)}h1{font-size:24px}}";

    private static final String JS =
            "document.querySelectorAll('.filters button').forEach(function(b){b.onclick=function(){"
            + "document.querySelectorAll('.filters button').forEach(function(x){x.classList.toggle('on',x===b)});"
            + "var f=b.dataset.f;document.querySelectorAll('.row').forEach(function(r){"
            + "r.hidden=!(f==='all'||r.dataset.f===f)})}});"
            + "var box=document.getElementById('box');"
            + "document.querySelectorAll('img.thumb').forEach(function(i){i.onclick=function(ev){"
            + "ev.preventDefault();box.querySelector('img').src=i.src;"
            + "box.querySelector('p').textContent=i.dataset.cap||'';box.hidden=false}});"
            + "box.onclick=function(){box.hidden=true};"
            + "document.onkeydown=function(e){if(e.key==='Escape')box.hidden=true};";
}
