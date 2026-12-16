package com.taptrak;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;

/** The report's JSON, Markdown and HTML, including what a run reads back from its history. */
public class RunReportTest {

    /** Home with three tap targets, a screen it opens, and a screen that wasn't captured. */
    static RunReport sample() {
        RunReport r = new RunReport();
        r.appLabel = "Pay <me> & co";
        r.appPackage = "com.example.pay";
        r.endReason = "Exploration complete.";
        r.picturesPath = "Pictures/TapTrak/Pay me";
        r.startedAt = 1_797_400_000_000L;
        r.endedAt = r.startedAt + 125_000;
        r.permissionsGranted = 2;

        RunReport.Entry home = entry(0, "Home", -1, 0, "Home", "001_Home.jpg", RunReport.Outcome.SAVED);
        home.elements.add(element("Settings", "tab", 1, "Settings_*[x]", false));
        home.elements.add(element("Dark mode", "switch", -1, null, true));
        home.elements.add(element(null, "button", -1, null, false));
        home.links.add(new String[]{"Profile", "1", "Settings_*[x]"});

        RunReport.Entry settings = entry(1, "Settings_*[x]", 0, 1, "Home/Settings", "001_Settings.jpg",
                RunReport.Outcome.LOAD_ERROR);
        settings.via = "Settings";
        settings.fullShot = "001_Settings (full page).jpg";
        settings.clip = "001_Settings (clip).mp4";
        settings.path.add("Home");

        RunReport.Entry gone = entry(2, "Blank page", 1, 2, "Home/Settings/Blank", null,
                RunReport.Outcome.BLANK);
        gone.via = "About";
        gone.path.add("Home");
        gone.path.add("Settings_*[x]");

        r.entries.add(home);
        r.entries.add(settings);
        r.entries.add(gone);
        return r;
    }

    private static RunReport.Entry entry(int id, String title, int parent, int depth, String folder,
                                         String shot, RunReport.Outcome outcome) {
        RunReport.Entry e = new RunReport.Entry();
        e.id = id;
        e.title = title;
        e.parent = parent;
        e.depth = depth;
        e.folder = folder;
        e.shot = shot;
        e.outcome = outcome;
        e.shotWidth = 1080;
        e.shotHeight = 2400;
        return e;
    }

    private static RunReport.Element element(String label, String kind, int target, String targetTitle,
                                             boolean inPlace) {
        RunReport.Element el = new RunReport.Element();
        el.label = label;
        el.kind = kind;
        el.bounds = new int[]{10, 20, 300, 140};
        el.target = target;
        el.targetTitle = targetTitle;
        el.inPlace = inPlace;
        el.tried = target >= 0 || inPlace;
        return el;
    }

    @Test
    public void jsonRoundTripKeepsTheRun() throws Exception {
        RunReport r = sample();
        RunReport back = RunReport.fromJson(new JSONObject(r.toJson()));

        assertEquals(r.appLabel, back.appLabel);
        assertEquals(r.appPackage, back.appPackage);
        assertEquals(r.endReason, back.endReason);
        assertEquals(r.picturesPath, back.picturesPath);
        assertEquals(r.startedAt, back.startedAt);
        assertEquals(r.endedAt, back.endedAt);
        assertEquals(r.permissionsGranted, back.permissionsGranted);
        assertEquals(3, back.entries.size());

        RunReport.Entry home = back.entries.get(0);
        assertEquals(-1, home.parent);
        assertEquals("001_Home.jpg", home.shot);
        assertEquals(1080, home.shotWidth);
        assertEquals(3, home.elements.size());
        assertEquals(1, home.elements.get(0).target);
        assertEquals("Settings_*[x]", home.elements.get(0).targetTitle);
        assertTrue(home.elements.get(1).inPlace);
        assertFalse(home.elements.get(2).tried);
        assertEquals("", home.elements.get(2).label);
        assertEquals(1, home.links.size());
        assertEquals("Settings_*[x]", home.links.get(0)[2]);

        RunReport.Entry settings = back.entries.get(1);
        assertEquals(0, settings.parent);
        assertEquals("Settings", settings.via);
        assertEquals(RunReport.Outcome.LOAD_ERROR, settings.outcome);
        assertEquals("001_Settings (full page).jpg", settings.fullShot);
        assertEquals("001_Settings (clip).mp4", settings.clip);
        assertEquals("Home", settings.path.get(0));

        RunReport.Entry gone = back.entries.get(2);
        assertNull(gone.shot);
        assertEquals(RunReport.Outcome.BLANK, gone.outcome);
        assertEquals(2, gone.path.size());
    }

    @Test
    public void keepsWhichScreenADuplicateLookedLike() throws Exception {
        RunReport r = sample();
        RunReport.Entry dup = entry(3, "Home again", 0, 1, "Home/Hide", null, RunReport.Outcome.DUPLICATE);
        dup.sameAs = "Home";
        r.entries.add(dup);
        JSONObject o = new JSONObject(r.toJson());
        assertEquals("Home", RunReport.fromJson(o).entries.get(3).sameAs);

        // Maps saved before "sameAs" was written fall back to the duplicate's own title.
        o.getJSONArray("screens").getJSONObject(3).remove("sameAs");
        RunReport back = RunReport.fromJson(o);
        assertEquals("Home again", back.entries.get(3).sameAs);
        assertNull(back.entries.get(0).sameAs);
    }

    @Test
    public void readsMapsFromBeforeTheHistoryExisted() throws Exception {
        // 3.5 maps had no millisecond times, no permission count and no outcome on some screens.
        JSONObject o = new JSONObject(sample().toJson());
        o.remove("startedAtMs");
        o.remove("endedAtMs");
        o.remove("permissionsGranted");
        o.getJSONArray("screens").getJSONObject(0).remove("outcome");
        o.getJSONArray("screens").getJSONObject(1).put("outcome", "something_new");
        RunReport back = RunReport.fromJson(o);
        assertEquals(0, back.startedAt);
        assertEquals(RunReport.Outcome.SAVED, back.entries.get(0).outcome);
        assertEquals(RunReport.Outcome.SAVED, back.entries.get(1).outcome);
    }

    @Test
    public void needsLookFollowsTheOutcome() {
        assertTrue(RunReport.needsLook("load_error"));
        assertTrue(RunReport.needsLook("blank"));
        assertFalse(RunReport.needsLook("saved"));
        assertFalse(RunReport.needsLook("duplicate"));
        assertFalse(RunReport.needsLook("not_an_outcome"));
        assertFalse(RunReport.needsLook(""));
    }

    @Test
    public void markdownMapsEveryScreenToItsScreenshot() {
        String md = sample().toMarkdown();
        assertTrue(md.startsWith("# "));
        assertTrue(md.contains("(#s0)"));
        assertTrue(md.contains("<a id=\"s1\"></a>"));
        assertTrue(md.contains("<screenshots/Home/001_Home.jpg>"));
        assertTrue(md.contains("<screenshots/Home/Settings/001_Settings.jpg>"));
        // Markdown in titles is escaped, so a title can't break a link or a table.
        assertTrue(md.contains("Settings\\_\\*\\[x\\]"));
        assertFalse(md.contains("|Settings_*[x]|"));
        // Every row of a tap-target table has the same number of cells.
        for (String line : md.split("\n")) {
            if (line.startsWith("| ") && !line.startsWith("| #")) {
                assertEquals(line, 5, line.split("(?<!\\\\)\\|", -1).length - 1);
            }
        }
    }

    @Test
    public void htmlEscapesWhatTheAppShowed() {
        RunReport r = sample();
        r.entries.get(0).title = "<script>alert(1)</script>";
        String html = r.toHtml(new File("does-not-exist"));
        assertTrue(html.startsWith("<!DOCTYPE html>"));
        assertFalse(html.contains("<script>alert(1)</script>"));
        assertTrue(html.contains("Pay &lt;me&gt; &amp; co"));
        assertTrue(html.trim().endsWith("</html>"));
    }

    @Test
    public void emptyRunStillWritesEveryFormat() throws Exception {
        RunReport r = new RunReport();
        r.appLabel = "Empty";
        r.appPackage = "com.example.empty";
        r.endReason = "Stopped.";
        r.picturesPath = "Pictures/TapTrak/Empty";
        assertTrue(r.toHtml(new File("none")).contains("</html>"));
        assertTrue(r.toMarkdown().contains("0 screens"));
        assertEquals(0, RunReport.fromJson(new JSONObject(r.toJson())).entries.size());
    }
}
