package com.taptrak;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.ContextWrapper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.List;

/** Runs saved to the history, listed per app. */
public class HistoryTest {

    private File dir;
    private ContextWrapper context;

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("history").toFile();
        context = new ContextWrapper(null) {
            @Override
            public File getFilesDir() { return dir; }
        };
    }

    @After
    public void tearDown() {
        delete(dir);
    }

    private static void delete(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) delete(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static RunReport run(String pkg, String label, long started) {
        RunReport r = RunReportTest.sample();
        r.appPackage = pkg;
        r.appLabel = label;
        r.startedAt = started;
        r.endedAt = started + 1000;
        return r;
    }

    @Test
    public void emptyHistoryListsNothing() {
        assertTrue(History.apps(context).isEmpty());
        assertTrue(History.runs(context, "com.none").isEmpty());
    }

    @Test
    public void runsAreGroupedByAppNewestFirst() {
        History.save(context, run("com.a", "Alpha", 1000));
        History.save(context, run("com.b", "Beta", 5000));
        History.save(context, run("com.a", "Alpha", 9000));

        List<History.App> apps = History.apps(context);
        assertEquals(2, apps.size());
        assertEquals("com.a", apps.get(0).pkg);           // its latest run is the newest
        assertEquals(2, apps.get(0).runs.size());
        assertEquals(9000, apps.get(0).runs.get(0).startedAt);
        assertEquals("com.b", apps.get(1).pkg);
    }

    @Test
    public void summaryCountsScreensShotsAndProblems() {
        History.save(context, run("com.a", "Alpha", 1000));
        History.Run r = History.runs(context, "com.a").get(0);
        assertEquals(3, r.screens);
        assertEquals(2, r.shots);
        assertEquals(2, r.needLook);                        // the load error and the blank page
        assertEquals(2, r.preview.size());
        assertEquals("Home/001_Home.jpg", r.preview.get(0));
        assertEquals(2, History.apps(context).get(0).shots());
    }

    @Test
    public void continuedRunReplacesItsEarlierCopy() {
        History.save(context, run("com.a", "Alpha", 1000));
        History.save(context, run("com.a", "Alpha", 1000));
        assertEquals(1, History.runs(context, "com.a").size());
    }

    @Test
    public void unreadableFilesAreSkipped() throws Exception {
        History.save(context, run("com.a", "Alpha", 1000));
        File broken = new File(new File(dir, "history/com.a"), "2000.json");
        try (FileOutputStream out = new FileOutputStream(broken)) {
            out.write("{not json".getBytes());
        }
        assertEquals(1, History.runs(context, "com.a").size());
    }

    @Test
    public void deleteRemovesTheRun() {
        History.save(context, run("com.a", "Alpha", 1000));
        History.delete(History.runs(context, "com.a").get(0));
        assertTrue(History.apps(context).isEmpty());
    }
}
