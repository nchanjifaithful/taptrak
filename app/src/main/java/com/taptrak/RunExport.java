package com.taptrak;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Packs a finished run for sharing: a ZIP of everything it produced, or a PDF with a page per
 * screen showing the screenshot, its numbered tap targets and where each one leads.
 */
final class RunExport {

    /** A written export: where it is, and the URI to share. */
    static final class Result {
        final Uri uri;
        final String path;
        final String name;
        final String mime;

        Result(Uri uri, String path, String name, String mime) {
            this.uri = uri;
            this.path = path;
            this.name = name;
            this.mime = mime;
        }
    }

    private static final int PAGE_W = 595;   // A4 at 72 dpi
    private static final int PAGE_H = 842;
    private static final int MARGIN = 36;
    private static final int SHOT_MAX_W = 260;

    private final Context context;
    private final RunReport report;
    private final String appFolder;

    RunExport(Context context, RunReport report) {
        this.context = context.getApplicationContext();
        this.report = report;
        this.appFolder = ScreenshotStore.safeName(report.appLabel, "App");
    }

    /** The run's report.html in Download/TapTrak/, if it's still there. */
    static Uri reportUri(Context context, RunReport report) {
        if (report == Crawler.lastReport && Crawler.lastReportUri != null) return Crawler.lastReportUri;
        String name = ScreenshotStore.reportBase(report) + " report.html";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try (Cursor c = context.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.DISPLAY_NAME + "=?", new String[]{name}, null)) {
                if (c != null && c.moveToFirst()) {
                    return android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                }
            } catch (RuntimeException ignored) {
            }
            return null;
        }
        File f = new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                ScreenshotStore.ROOT), name);
        return f.isFile() ? Uri.fromFile(f) : null;
    }

    /** Writes the run as a PDF or ZIP in Download/TapTrak/, then offers to share it. */
    static void share(android.app.Activity activity, RunReport report, boolean pdf) {
        if (report == null || sharing) return;
        sharing = true;
        String kind = pdf ? "PDF" : "ZIP";
        android.widget.Toast.makeText(activity, activity.getString(R.string.export_working, kind),
                android.widget.Toast.LENGTH_SHORT).show();
        Context app = activity.getApplicationContext();
        new Thread(() -> {
            Result result;
            try {
                RunExport export = new RunExport(app, report);
                result = pdf ? export.pdf() : export.zip();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                result = null;
            }
            Result done = result;
            activity.runOnUiThread(() -> {
                sharing = false;
                if (done == null) {
                    android.widget.Toast.makeText(activity, activity.getString(R.string.export_failed, kind),
                            android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                android.widget.Toast.makeText(activity, activity.getString(R.string.export_saved, done.path),
                        android.widget.Toast.LENGTH_LONG).show();
                android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType(done.mime)
                        .putExtra(android.content.Intent.EXTRA_STREAM, done.uri)
                        .putExtra(android.content.Intent.EXTRA_TITLE, done.name)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                // The share sheet and the app chosen both need to read the file.
                android.content.ClipData clip = android.content.ClipData.newUri(
                        activity.getContentResolver(), done.name, done.uri);
                send.setClipData(clip);
                android.content.Intent chooser = android.content.Intent.createChooser(send, null)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                chooser.setClipData(clip);
                try {
                    activity.startActivity(chooser);
                } catch (android.content.ActivityNotFoundException ignored) {
                    // Saved in Downloads all the same.
                }
            });
        }, "export").start();
    }

    private static boolean sharing;

    // ---- ZIP ----------------------------------------------------------------

    Result zip() throws IOException {
        String name = ScreenshotStore.reportBase(report) + ".zip";
        Target t = open(name, "application/zip");
        try (ZipOutputStream zip = new ZipOutputStream(t.out)) {
            put(zip, "report.html", streamOf(reportUri(context, report)));
            putBytes(zip, "INDEX.md", report.toMarkdown().getBytes(StandardCharsets.UTF_8));
            putBytes(zip, "map.json", report.toJson().getBytes(StandardCharsets.UTF_8));
            File files = new File(context.getExternalFilesDir(ScreenshotStore.ROOT), appFolder);
            File map = new File(files, ScreenshotStore.MAP_NAME);
            if (map.isFile()) put(zip, ScreenshotStore.MAP_NAME, new FileInputStream(map));
            for (RunReport.Entry e : report.entries) {
                if (e.shot == null) continue;
                String dir = "screenshots/" + e.folder + "/";
                put(zip, dir + e.shot, image(e.folder, e.shot));
                if (e.fullShot != null) put(zip, dir + e.fullShot, image(e.folder, e.fullShot));
                if (e.clip != null) put(zip, dir + e.clip, video(e.folder, e.clip));
                File text = new File(new File(files, e.folder), e.shot.replaceFirst("\\.jpg$", ".txt"));
                if (text.isFile()) put(zip, "text/" + e.folder + "/" + text.getName(), new FileInputStream(text));
            }
        } catch (IOException | RuntimeException ex) {
            t.fail();
            throw ex instanceof IOException ? (IOException) ex : new IOException(ex);
        }
        return t.done();
    }

    private static void put(ZipOutputStream zip, String path, InputStream in) throws IOException {
        if (in == null) return;
        try (InputStream src = in) {
            zip.putNextEntry(new ZipEntry(path));
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = src.read(buf)) > 0) zip.write(buf, 0, n);
            zip.closeEntry();
        }
    }

    private static void putBytes(ZipOutputStream zip, String path, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(bytes);
        zip.closeEntry();
    }

    // ---- PDF ----------------------------------------------------------------

    Result pdf() throws IOException {
        PdfDocument doc = new PdfDocument();
        try {
            cover(doc);
            int page = 2;
            for (RunReport.Entry e : report.entries) screenPage(doc, e, page++);
            String name = ScreenshotStore.reportBase(report) + ".pdf";
            Target t = open(name, "application/pdf");
            try {
                doc.writeTo(t.out);
                t.out.close();
            } catch (IOException | RuntimeException ex) {
                t.fail();
                throw ex instanceof IOException ? (IOException) ex : new IOException(ex);
            }
            return t.done();
        } finally {
            doc.close();
        }
    }

    private void cover(PdfDocument doc) {
        PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create());
        Canvas c = page.getCanvas();
        float y = MARGIN + 30;
        y = text(c, "TapTrak capture report", MARGIN, y, 11, false, 0xFF5D6470);
        y = text(c, report.appLabel, MARGIN, y + 6, 26, true, Color.BLACK);
        y = text(c, report.appPackage + "  ·  " + java.text.DateFormat.getDateTimeInstance()
                .format(new java.util.Date(report.startedAt)), MARGIN, y + 2, 11, false, 0xFF5D6470);
        y = text(c, report.endReason, MARGIN, y + 8, 12, false, Color.BLACK);
        int saved = 0, look = 0;
        for (RunReport.Entry e : report.entries) {
            if (e.shot != null) saved++;
            if (e.outcome.needsLook()) look++;
        }
        y = text(c, report.entries.size() + " screens found  ·  " + saved + " screenshots  ·  " + look
                + " need a look", MARGIN, y + 16, 13, true, Color.BLACK);
        y += 18;
        y = text(c, "Screens", MARGIN, y, 14, true, Color.BLACK);
        int n = 2;
        for (RunReport.Entry e : report.entries) {
            if (y > PAGE_H - MARGIN - 14) break;
            String indent = repeat("    ", Math.min(e.depth, 8));
            String flag = e.outcome.needsLook() ? "  [" + e.outcome.label + "]" : "";
            y = text(c, indent + e.title + flag + "  ·  page " + n++, MARGIN, y + 2, 10,
                    false, e.outcome.needsLook() ? 0xFF9A5B00 : Color.BLACK);
        }
        doc.finishPage(page);
    }

    private void screenPage(PdfDocument doc, RunReport.Entry e, int number) {
        PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, number).create());
        Canvas c = page.getCanvas();
        float y = MARGIN + 14;
        if (!e.path.isEmpty()) {
            y = text(c, android.text.TextUtils.join("  ›  ", e.path), MARGIN, y, 9, false, 0xFF5D6470);
        }
        y = text(c, e.title, MARGIN, y + 2, 18, true, Color.BLACK);
        StringBuilder meta = new StringBuilder();
        if (e.depth > 0) meta.append("Opened with “").append(e.via == null || e.via.isEmpty() ? "an unlabelled button" : e.via).append("”");
        if (e.shot != null) meta.append(meta.length() > 0 ? "  ·  " : "").append(e.folder).append('/').append(e.shot);
        if (meta.length() > 0) y = text(c, meta.toString(), MARGIN, y + 2, 9, false, 0xFF5D6470);
        if (e.outcome.needsLook() || e.outcome == RunReport.Outcome.DUPLICATE) {
            y = text(c, e.outcome.label + ": " + (e.note != null ? e.note : e.outcome.explanation),
                    MARGIN, y + 4, 10, false, 0xFF9A5B00);
        }
        y += 12;

        float shotBottom = y;
        Bitmap shot = e.shot == null ? null : decode(e.folder, e.shot);
        if (shot != null) {
            float scale = Math.min(SHOT_MAX_W / (float) shot.getWidth(),
                    (PAGE_H - MARGIN - y) / (float) shot.getHeight());
            float w = shot.getWidth() * scale, h = shot.getHeight() * scale;
            RectF dst = new RectF(MARGIN, y, MARGIN + w, y + h);
            c.drawBitmap(shot, null, dst, new Paint(Paint.FILTER_BITMAP_FLAG));
            shot.recycle();
            Paint frame = new Paint();
            frame.setStyle(Paint.Style.STROKE);
            frame.setColor(0xFFE3E6EB);
            c.drawRoundRect(dst, 4, 4, frame);
            marks(c, e, dst);
            shotBottom = y + h;
        } else {
            text(c, "No screenshot", MARGIN, y + 20, 12, false, 0xFF5D6470);
        }

        // The key, beside the screenshot.
        float kx = MARGIN + SHOT_MAX_W + 22, ky = y;
        if (e.elements.isEmpty()) {
            text(c, "Nothing tappable was found on this screen.", kx, ky + 4, 10, false, 0xFF5D6470);
        } else {
            ky = text(c, "Tap targets", kx, ky + 4, 12, true, Color.BLACK);
            int i = 1;
            for (RunReport.Element el : e.elements) {
                if (ky > PAGE_H - MARGIN - 12) {
                    text(c, "… and " + (e.elements.size() - i + 1) + " more", kx, ky + 2, 9, false, 0xFF5D6470);
                    break;
                }
                String label = el.label == null || el.label.isEmpty() ? "(unlabelled " + el.kind + ")" : el.label;
                String where = el.target >= 0 ? "→ " + el.targetTitle
                        : el.inPlace ? "changes this screen" : el.tried ? "led nowhere new" : "not tried";
                ky = text(c, i++ + ".  " + label + "   " + where, kx, ky + 3, 9.5f, false,
                        el.target >= 0 ? Color.BLACK : 0xFF5D6470);
            }
        }
        doc.finishPage(page);
    }

    /** Numbered boxes over the screenshot, matching the key. */
    private static void marks(Canvas c, RunReport.Entry e, RectF dst) {
        if (e.shotWidth <= 0 || e.elements.isEmpty()) return;
        float sx = dst.width() / e.shotWidth, sy = dst.height() / e.shotHeight;
        Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(1.2f);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        TextPaint num = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        num.setColor(Color.WHITE);
        num.setTextSize(6.5f);
        num.setTypeface(Typeface.DEFAULT_BOLD);
        num.setTextAlign(Paint.Align.CENTER);
        int i = 1;
        for (RunReport.Element el : e.elements) {
            int color = el.target >= 0 ? 0xFF2856B6 : 0xFF888888;
            box.setColor(color);
            dot.setColor(color);
            RectF r = new RectF(dst.left + el.bounds[0] * sx, dst.top + el.bounds[1] * sy,
                    dst.left + el.bounds[2] * sx, dst.top + el.bounds[3] * sy);
            c.drawRoundRect(r, 2, 2, box);
            float cx = Math.max(dst.left + 5, r.left + 5), cy = Math.max(dst.top + 5, r.top + 5);
            c.drawCircle(cx, cy, 5, dot);
            c.drawText(String.valueOf(i++), cx, cy + 2.3f, num);
        }
    }

    /** Draws wrapped text and returns the y below it. */
    private static float text(Canvas c, String s, float x, float y, float size, boolean bold, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(size);
        p.setColor(color);
        if (bold) p.setTypeface(Typeface.DEFAULT_BOLD);
        int width = (int) (PAGE_W - MARGIN - x);
        StaticLayout layout = new StaticLayout(s == null ? "" : s, p, width,
                Layout.Alignment.ALIGN_NORMAL, 1.1f, 0, false);
        c.save();
        c.translate(x, y);
        layout.draw(c);
        c.restore();
        return y + layout.getHeight();
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    private Bitmap decode(String folder, String name) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = 3;                       // about 360 px wide: plenty at this size
        try (InputStream in = image(folder, name)) {
            return in == null ? null : BitmapFactory.decodeStream(in, null, o);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    // ---- Finding the run's files ---------------------------------------------

    private InputStream image(String folder, String name) {
        return media(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, folder, name);
    }

    private InputStream video(String folder, String name) {
        return media(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, folder, name);
    }

    private InputStream media(Uri collection, String folder, String name) {
        String dir = Environment.DIRECTORY_PICTURES + "/" + ScreenshotStore.ROOT + "/" + appFolder + "/" + folder;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try (Cursor cur = context.getContentResolver().query(collection,
                        new String[]{MediaStore.MediaColumns._ID},
                        MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                        new String[]{dir + "/", name}, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                    if (cur == null || !cur.moveToFirst()) return null;
                    return context.getContentResolver().openInputStream(
                            android.content.ContentUris.withAppendedId(collection, cur.getLong(0)));
                }
            }
            File f = new File(Environment.getExternalStorageDirectory(), dir + "/" + name);
            return f.isFile() ? new FileInputStream(f) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private InputStream streamOf(Uri uri) {
        if (uri == null) return null;
        try {
            return context.getContentResolver().openInputStream(uri);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ---- Writing to Download/TapTrak/ --------------------------------------

    private final class Target {
        final OutputStream out;
        final Uri uri;
        final File file;
        final String name;
        final String mime;

        Target(OutputStream out, Uri uri, File file, String name, String mime) {
            this.out = out;
            this.uri = uri;
            this.file = file;
            this.name = name;
            this.mime = mime;
        }

        void fail() {
            try { out.close(); } catch (IOException ignored) { }
            if (uri != null) context.getContentResolver().delete(uri, null, null);
            //noinspection ResultOfMethodCallIgnored
            if (file != null) file.delete();
        }

        Result done() throws IOException {
            try { out.close(); } catch (IOException ignored) { }
            String path = Environment.DIRECTORY_DOWNLOADS + "/" + ScreenshotStore.ROOT + "/" + name;
            if (uri != null) return new Result(uri, path, name, mime);
            final Uri[] scanned = new Uri[1];
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            MediaScannerConnection.scanFile(context, new String[]{file.getPath()}, new String[]{mime},
                    (p, u) -> { scanned[0] = u; latch.countDown(); });
            try { latch.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            if (scanned[0] == null) throw new IOException("not indexed");
            return new Result(scanned[0], path, name, mime);
        }
    }

    private Target open(String name, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + ScreenshotStore.ROOT);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("can't create " + name);
            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) throw new IOException("can't write " + name);
            return new Target(out, uri, null, name, mime);
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                ScreenshotStore.ROOT);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't create " + dir);
        File file = new File(dir, name);
        return new Target(new FileOutputStream(file), null, file, name, mime);
    }
}
