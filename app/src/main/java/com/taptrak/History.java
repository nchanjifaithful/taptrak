package com.taptrak;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every finished run, kept as its map.json in the app's own storage
 * ({@code files/history/<package>/<started>.json}), so the Library can list the apps captured
 * and show each run's screenshots. A continued run keeps its start time, so it replaces itself.
 */
final class History {

    /** One run, as listed in the Library. */
    static final class Run {
        File file;
        String app;
        String pkg;
        long startedAt;
        long endedAt;
        int screens;
        int shots;
        int needLook;
        /** The first few screenshots, as paths under the app's Pictures folder. */
        final List<String> preview = new ArrayList<>();
        String picturesPath;
    }

    /** All runs of one app, newest first. */
    static final class App {
        String pkg;
        String label;
        final List<Run> runs = new ArrayList<>();
        int shots() { int n = 0; for (Run r : runs) n += r.shots; return n; }
    }

    private static final int PREVIEW = 4;

    private History() {}

    private static File dir(Context context) {
        return new File(context.getFilesDir(), "history");
    }

    static void save(Context context, RunReport report) {
        File d = new File(dir(context), report.appPackage);
        if (!d.isDirectory() && !d.mkdirs()) return;
        try (FileOutputStream out = new FileOutputStream(new File(d, report.startedAt + ".json"))) {
            out.write(report.toJson().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) {
        }
    }

    /** Every app with at least one run, the most recently captured first. */
    static List<App> apps(Context context) {
        List<Run> all = new ArrayList<>();
        File[] pkgs = dir(context).listFiles();
        if (pkgs != null) {
            for (File p : pkgs) {
                File[] files = p.listFiles((d, n) -> n.endsWith(".json"));
                if (files == null) continue;
                for (File f : files) {
                    Run r = summary(f);
                    if (r != null) all.add(r);
                }
            }
        }
        all.sort((a, b) -> Long.compare(b.endedAt, a.endedAt));
        Map<String, App> byPkg = new LinkedHashMap<>();
        for (Run r : all) {
            App a = byPkg.get(r.pkg);
            if (a == null) {
                a = new App();
                a.pkg = r.pkg;
                a.label = r.app;
                byPkg.put(r.pkg, a);
            }
            a.runs.add(r);
        }
        return new ArrayList<>(byPkg.values());
    }

    static List<Run> runs(Context context, String pkg) {
        for (App a : apps(context)) if (a.pkg.equals(pkg)) return a.runs;
        return new ArrayList<>();
    }

    static JSONObject read(File f) throws IOException, JSONException {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return new JSONObject(new String(b, StandardCharsets.UTF_8));
    }

    static void delete(Run run) {
        //noinspection ResultOfMethodCallIgnored
        run.file.delete();
    }

    private static Run summary(File f) {
        try {
            JSONObject o = read(f);
            Run r = new Run();
            r.file = f;
            r.app = o.optString("app", "App");
            r.pkg = o.optString("package", f.getParentFile() == null ? "" : f.getParentFile().getName());
            r.startedAt = o.optLong("startedAtMs", f.lastModified());
            r.endedAt = o.optLong("endedAtMs", f.lastModified());
            r.picturesPath = o.optString("screenshotsFolder");
            org.json.JSONArray screens = o.getJSONArray("screens");
            r.screens = screens.length();
            for (int i = 0; i < screens.length(); i++) {
                JSONObject s = screens.getJSONObject(i);
                String outcome = s.optString("outcome");
                if (!s.isNull("screenshot")) {
                    r.shots++;
                    if (r.preview.size() < PREVIEW) r.preview.add(s.getString("screenshot"));
                }
                if (RunReport.needsLook(outcome)) r.needLook++;
            }
            return r;
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }
}
