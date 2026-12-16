package com.taptrak;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/**
 * Writes screenshots to {@code Pictures/TapTrak/<App>/<Folder>/<Subfolder>/}, where
 * they show up in the gallery and any file manager. Encoding happens on its own
 * thread so the crawl doesn't wait for it.
 */
final class ScreenshotStore {

    static final String ROOT = "TapTrak";
    /** Separates folder levels in the paths the engine passes in. */
    static final String SEPARATOR = "/";
    private static final int MAX_NAME = 40;
    static final String MAP_NAME = "App map.txt";
    private static final int JPEG_QUALITY = 95;
    /** Full-size frames waiting to be written, before the crawl has to wait its turn. */
    private static final int MAX_QUEUED = 4;
    /** How many numbers a screenshot may skip past names an earlier install left behind. */
    private static final int MAX_NAME_TRIES = 200;

    private final Context context;
    private final String appFolder;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final Semaphore queueSlots = new Semaphore(MAX_QUEUED);
    /** Clips are large in memory until encoded: one waits at a time. */
    private final Semaphore clipSlot = new Semaphore(1);
    private final Map<String, Integer> perFolder = new HashMap<>();
    /** Highest number earlier runs used in each folder. */
    private final Map<String, Integer> existing = new HashMap<>();
    private final List<Uri> savedUris = new ArrayList<>();
    private final List<File> savedFiles = new ArrayList<>();
    /** This run's thumbnails, for the report. */
    private final File thumbDir;
    private static final int THUMB_WIDTH = 360;
    private static final int THUMB_QUALITY = 72;

    ScreenshotStore(Context context, String appLabel) { this(context, appLabel, false); }

    /** {@code keepThumbs} keeps the thumbnails of a run being continued. */
    ScreenshotStore(Context context, String appLabel, boolean keepThumbs) {
        this.context = context.getApplicationContext();
        this.appFolder = safeName(appLabel, "App");
        this.thumbDir = new File(new File(this.context.getFilesDir(), "report-thumbs"), appFolder);
        if (!keepThumbs) writer.execute(this::clearThumbs);
        seedNumbering();
    }

    /**
     * Continues each folder's numbering after what earlier runs saved there, so a new run never
     * reuses a name: the gallery would rename the image and its text file wouldn't match.
     */
    private void seedNumbering() {
        String prefix = Environment.DIRECTORY_PICTURES + "/" + ROOT + "/" + appFolder + "/";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                String[] cols = {MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DISPLAY_NAME};
                try (android.database.Cursor c = context.getContentResolver().query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols,
                        MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?",
                        new String[]{prefix + "%"}, null)) {
                    while (c != null && c.moveToNext()) {
                        String rel = c.getString(0);
                        if (rel == null) continue;
                        String folder = rel.substring(prefix.length());
                        if (folder.endsWith("/")) folder = folder.substring(0, folder.length() - 1);
                        noteExisting(folder, c.getString(1));
                    }
                }
            } else {
                File pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
                seedFromDir(new File(new File(pictures, ROOT), appFolder), "");
            }
        } catch (RuntimeException ignored) {
            // Numbering then starts at 1, as before.
        }
    }

    private void seedFromDir(File dir, String folder) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) seedFromDir(f, folder.isEmpty() ? f.getName() : folder + "/" + f.getName());
            else noteExisting(folder, f.getName());
        }
    }

    private void noteExisting(String folder, String name) {
        if (name == null || name.length() < 4 || name.charAt(3) != '_') return;
        try {
            int index = Integer.parseInt(name.substring(0, 3));
            Integer known = existing.get(folder);
            if (known == null || index > known) existing.put(folder, index);
        } catch (NumberFormatException ignored) {
        }
    }

    static String displayPath(String appLabel) {
        return Environment.DIRECTORY_PICTURES + "/" + ROOT + "/" + safeName(appLabel, "App");
    }

    int folderCount() { return perFolder.size(); }

    /** Queues the bitmap for writing, and recycles it afterwards. */
    String save(Bitmap bitmap, String folderPath, String screenTitle) {
        return save(bitmap, folderPath, screenTitle, null);
    }

    /**
     * Queues the screenshot for writing and, when {@code textContent} is given, writes a
     * matching {@code .txt} of everything on the screen next to it. The bitmap is recycled after.
     * Returns the screenshot's file name.
     */
    String save(Bitmap bitmap, String folderPath, String screenTitle, String textContent) {
        String folder = safePath(folderPath);
        Integer last = perFolder.get(folder);
        if (last == null) last = existing.get(folder);
        int index = last == null ? 1 : last + 1;
        String title = safeName(screenTitle, "Screen");
        String base = String.format(Locale.US, "%03d_%s", index, title);
        Uri reserved = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android hides an earlier install's files from this one, so the numbering above can
            // land on a name that is taken; Android would then save under "name (1).jpg" and the
            // report would point at the old image. Claim the name first, and move on if taken.
            for (int tries = 0; tries < MAX_NAME_TRIES; tries++) {
                reserved = reserve(folder, base + ".jpg");
                if (reserved != Uri.EMPTY) break;
                index++;
                base = String.format(Locale.US, "%03d_%s", index, title);
            }
            if (reserved == Uri.EMPTY) reserved = null;
        }
        perFolder.put(folder, index);
        String name = base + ".jpg";
        String textName = base + ".txt";
        Uri claimed = reserved;

        queueSlots.acquireUninterruptibly();
        writer.execute(() -> {
            try {
                boolean ok = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? saveToMediaStore(bitmap, folder, name, claimed)
                        : saveToFile(bitmap, folder, name);
                if (!ok) Crawler.status(context.getString(R.string.status_save_failed));
                if (textContent != null && !textContent.isEmpty()) saveText(folder, textName, textContent);
            } finally {
                bitmap.recycle();
                queueSlots.release();
            }
        });
        return name;
    }

    /**
     * Queues a full-length screenshot, named after the screen's own screenshot. Returns its file
     * name. The bitmap is recycled after.
     */
    String saveFullPage(Bitmap bitmap, String folderPath, String shotName) {
        String folder = safePath(folderPath);
        String name = shotName.replaceFirst("\\.jpg$", "") + " (full page).jpg";
        queueSlots.acquireUninterruptibly();
        writer.execute(() -> {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToMediaStore(bitmap, folder, name, null);
                else saveToFile(bitmap, folder, name);
            } finally {
                bitmap.recycle();
                queueSlots.release();
            }
        });
        return name;
    }

    /**
     * Queues a clip for encoding, named after the screenshot it leads to. Returns its file name.
     * The frames are recycled after.
     */
    String saveClip(List<Bitmap> frames, long[] timesMs, String folderPath, String shotName) {
        String folder = safePath(folderPath);
        String name = shotName.replaceFirst("\\.jpg$", "") + " (clip).mp4";
        clipSlot.acquireUninterruptibly();
        writer.execute(() -> {
            File temp = new File(context.getCacheDir(), "clip.mp4");
            try {
                if (ClipEncoder.encode(frames, timesMs, temp)) copyVideo(temp, folder, name);
            } finally {
                for (Bitmap b : frames) b.recycle();
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                clipSlot.release();
            }
        });
        return name;
    }

    private void copyVideo(File temp, String folder, String name) {
        try (java.io.InputStream in = new java.io.FileInputStream(temp)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = context.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                values.put(MediaStore.Video.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/" + ROOT + "/" + appFolder + "/" + folder);
                Uri uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return;
                try (OutputStream out = resolver.openOutputStream(uri)) {
                    if (out != null) copy(in, out);
                }
                savedUris.add(uri);
            } else {
                File pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
                File dir = new File(new File(new File(pictures, ROOT), appFolder), folder);
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                File file = new File(dir, name);
                try (OutputStream out = new FileOutputStream(file)) {
                    copy(in, out);
                }
                savedFiles.add(file);
                MediaScannerConnection.scanFile(context, new String[]{file.getPath()}, new String[]{"video/mp4"}, null);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static void copy(java.io.InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    /** Queues a small copy of the screenshot for the report. Returns its file name. */
    String saveThumb(Bitmap bitmap, int index) {
        int height = Math.max(1, bitmap.getHeight() * THUMB_WIDTH / Math.max(1, bitmap.getWidth()));
        Bitmap small = Bitmap.createScaledBitmap(bitmap, THUMB_WIDTH, height, true);
        String name = "t" + index + ".jpg";
        writer.execute(() -> {
            try {
                if (!thumbDir.isDirectory() && !thumbDir.mkdirs()) return;
                try (FileOutputStream out = new FileOutputStream(new File(thumbDir, name))) {
                    small.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out);
                }
            } catch (IOException | RuntimeException ignored) {
            } finally {
                if (small != bitmap) small.recycle();
            }
        });
        return name;
    }

    private void clearThumbs() {
        File[] files = thumbDir.listFiles();
        if (files != null) for (File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    /**
     * Writes the run's report to {@code Download/TapTrak/}, once every screenshot and thumbnail
     * queued before it is written, and makes it the one MainActivity offers to open.
     */
    void saveReport(RunReport report) {
        writer.execute(() -> {
            try {
                byte[] html = report.toHtml(thumbDir).getBytes(StandardCharsets.UTF_8);
                String base = reportBase(report);
                String name = base + " report.html";
                Uri uri = writeDownload(name, html, "text/html");
                writeDownload(base + " map.json", report.toJson().getBytes(StandardCharsets.UTF_8),
                        "application/json");
                Crawler.lastReport = report;
                History.save(context, report);
                if (uri != null) {
                    Crawler.lastReportUri = uri;
                    Crawler.lastReportPath = Environment.DIRECTORY_DOWNLOADS + "/" + ROOT + "/" + name;
                    Crawler.notifyChanged();
                }
            } catch (RuntimeException ignored) {
            }
        });
    }

    /** The start of every file name a run writes to Download/TapTrak/: "<App> <date and time>". */
    static String reportBase(RunReport report) {
        return safeName(report.appLabel, "App") + " "
                + new java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US)
                        .format(new java.util.Date(report.endedAt));
    }

    /** Writes a file to Download/TapTrak/ and returns a content URI another app can open. */
    Uri writeDownload(String name, byte[] bytes, String mime) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? downloadToMediaStore(context, name, bytes, mime) : downloadToFile(context, name, bytes, mime);
    }

    @android.annotation.TargetApi(29)
    static Uri downloadToMediaStore(Context context, String name, byte[] html, String mime) {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, mime);
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + ROOT);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) return null;
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IOException("no stream");
            out.write(html);
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            return null;
        }
        return uri;
    }

    static Uri downloadToFile(Context context, String name, byte[] html, String mime) {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), ROOT);
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        File file = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(html);
        } catch (IOException e) {
            return null;
        }
        final Uri[] scanned = new Uri[1];
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        MediaScannerConnection.scanFile(context, new String[]{file.getPath()}, new String[]{mime},
                (path, uri) -> { scanned[0] = uri; done.countDown(); });
        try { done.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return scanned[0];
    }

    /** Replaces the app map, a text file next to the screens' text files. */
    void saveMap(String text) {
        writer.execute(() -> {
            try {
                File base = context.getExternalFilesDir(ROOT);
                if (base == null) return;
                File dir = new File(base, appFolder);
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                try (FileOutputStream out = new FileOutputStream(new File(dir, MAP_NAME))) {
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException | RuntimeException ignored) {
            }
        });
    }

    /**
     * Writes the screen's text to the app's own folder
     * ({@code Android/data/.../files/TapTrak/<App>/<Folder>/}), which needs no permission on
     * any Android version. Named to match its screenshot.
     */
    private void saveText(String folder, String textName, String text) {
        try {
            File base = context.getExternalFilesDir(ROOT);
            if (base == null) return;
            File dir = new File(new File(base, appFolder), folder);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            try (FileOutputStream out = new FileOutputStream(new File(dir, textName))) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    /** Removes only what this run saved, so Restart starts clean without touching earlier runs. */
    void deleteRunShots() {
        perFolder.clear();
        Crawler.lastShotUri = null;
        writer.execute(() -> {
            clearThumbs();
            ContentResolver resolver = context.getContentResolver();
            for (Uri uri : savedUris) {
                try { resolver.delete(uri, null, null); } catch (RuntimeException ignored) {}
            }
            for (File file : savedFiles) {
                if (file.delete()) {
                    MediaScannerConnection.scanFile(context, new String[]{file.getPath()}, null, null);
                }
            }
            savedUris.clear();
            savedFiles.clear();
            Crawler.lastShotUri = null;
        });
    }

    /** Finishes what's queued, then releases the thread. */
    void close() { writer.shutdown(); }

    /**
     * Inserts a pending image entry under exactly this name. Returns its uri, {@link Uri#EMPTY}
     * if the name is taken, or null if MediaStore refused (the write then tries again on its own).
     */
    private Uri reserve(String folder, String name) {
        ContentResolver resolver = context.getContentResolver();
        try {
            // Android settles a name clash when the file is created, which for a pending entry is
            // only when it is published. So create it published, check its name, then hide it
            // again (pending) until the image is written.
            ContentValues values = imageValues(folder, name);
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return null;
            String actual = null;
            try (android.database.Cursor c = resolver.query(uri,
                    new String[]{MediaStore.Images.Media.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) actual = c.getString(0);
            }
            if (actual != null && !actual.equals(name)) {
                resolver.delete(uri, null, null);
                return Uri.EMPTY;
            }
            ContentValues pending = new ContentValues();
            pending.put(MediaStore.Images.Media.IS_PENDING, 1);
            resolver.update(uri, pending, null, null);
            return uri;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private ContentValues imageValues(String folder, String name) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/" + ROOT + "/" + appFolder + "/" + folder);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        return values;
    }

    private boolean saveToMediaStore(Bitmap bitmap, String folder, String name, Uri reserved) {
        ContentResolver resolver = context.getContentResolver();
        Uri uri = reserved != null ? reserved
                : resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, imageValues(folder, name));
        if (uri == null) return false;
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null || !bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                resolver.delete(uri, null, null);
                return false;
            }
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            return false;
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.IS_PENDING, 0);
        resolver.update(uri, values, null, null);
        savedUris.add(uri);
        Crawler.lastShotUri = uri;
        return true;
    }

    private boolean saveToFile(Bitmap bitmap, String folder, String name) {
        File pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        File dir = new File(new File(new File(pictures, ROOT), appFolder), folder);
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        File file = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return false;
        } catch (IOException e) {
            return false;
        }
        savedFiles.add(file);
        MediaScannerConnection.scanFile(context, new String[]{file.getPath()}, new String[]{"image/jpeg"},
                (path, uri) -> { if (uri != null) Crawler.lastShotUri = uri; });
        return true;
    }

    private static String safePath(String path) {
        StringBuilder out = new StringBuilder();
        for (String part : path.split(SEPARATOR)) {
            if (out.length() > 0) out.append(SEPARATOR);
            out.append(safeName(part, "Screen"));
        }
        return out.toString();
    }

    static String safeName(String raw, String fallback) {
        String s = raw == null ? "" : raw.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ")
                .replaceAll("\\s+", " ").trim();
        while (s.startsWith(".")) s = s.substring(1).trim();
        if (s.length() > MAX_NAME) s = s.substring(0, MAX_NAME).trim();
        return s.isEmpty() ? fallback : s;
    }
}
