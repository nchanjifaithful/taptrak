package com.taptrak;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads saved screenshots for the Library: finds each one in the media store by the path the
 * run recorded, decodes it at the size it's shown, and keeps recent ones in memory.
 */
final class ShotImages {

    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 8)) {
                @Override
                protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
            };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ShotImages() {}

    /**
     * Shows the screenshot at {@code picturesPath/relative} in the view, decoded to about
     * {@code width} pixels wide. A view reused for another screenshot meanwhile is left alone.
     */
    static void into(ImageView view, String picturesPath, String relative, int width) {
        String key = picturesPath + "/" + relative + "@" + width;
        view.setTag(R.id.shotKey, key);
        Bitmap hit = CACHE.get(key);
        if (hit != null) { show(view, hit); return; }
        view.setImageDrawable(null);
        Context context = view.getContext().getApplicationContext();
        POOL.execute(() -> {
            Bitmap b = decode(context, picturesPath, relative, width);
            if (b != null) CACHE.put(key, b);
            MAIN.post(() -> {
                if (key.equals(view.getTag(R.id.shotKey))) show(view, b);
            });
        });
    }

    /** Fills the view from the top of the screenshot, where a screen's title and header are. */
    private static void show(ImageView view, Bitmap b) {
        view.setImageBitmap(b);
        if (b == null) return;
        view.setScaleType(ImageView.ScaleType.MATRIX);
        Runnable fit = () -> {
            int w = view.getWidth(), h = view.getHeight();
            if (w == 0 || h == 0) return;
            float s = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(s, s);
            m.postTranslate((w - b.getWidth() * s) / 2f, 0);
            view.setImageMatrix(m);
        };
        if (view.getWidth() > 0) fit.run();
        else view.post(fit);
    }

    /** The content URI of a saved file, or null if it's gone. */
    static Uri uri(Context context, String picturesPath, String relative) {
        int slash = relative.lastIndexOf('/');
        String folder = slash < 0 ? "" : relative.substring(0, slash + 1);
        String name = relative.substring(slash + 1);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            boolean video = name.endsWith(".mp4");
            Uri collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] cols = {MediaStore.MediaColumns._ID};
            try (Cursor c = context.getContentResolver().query(collection, cols,
                    MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    new String[]{picturesPath + "/" + folder, name}, null)) {
                if (c != null && c.moveToFirst()) return ContentUris.withAppendedId(collection, c.getLong(0));
            } catch (RuntimeException ignored) {
            }
            return null;
        }
        File f = new File(Environment.getExternalStorageDirectory(), picturesPath + "/" + relative);
        return f.isFile() ? Uri.fromFile(f) : null;
    }

    static Bitmap decode(Context context, String picturesPath, String relative, int width) {
        Uri uri = uri(context, picturesPath, relative);
        if (uri == null) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= width) opts.inSampleSize *= 2;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }
}
