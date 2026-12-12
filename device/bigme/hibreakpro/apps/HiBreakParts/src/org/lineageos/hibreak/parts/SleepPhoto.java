/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * The sleep screen's photo (Settings > Display > E-ink & front light > Sleep screen > Style:
 * Polaroid), in this app's device-protected storage (shown before the first unlock too):
 * <ul>
 * <li>{@link #sourceFile}: the picked photo, upright and at most {@link #SOURCE_MAX} pixels on
 * its long side, kept so the crop can be changed later without picking it again
 * ({@link SleepPhotoCropActivity}); a newly picked one waits in {@link #newSourceFile} until
 * its crop is confirmed;</li>
 * <li>{@link Keys#SLEEP_PHOTO_CROP}: the chosen crop ({@link Crop});</li>
 * <li>{@link #file}: what SystemUI draws, through {@link SleepPhotoProvider}: the crop at the
 * size of the print's picture ({@link #photoArea}), so SystemUI draws it pixel for pixel, made
 * for the panel's 16 greys ({@link Recipe}). {@link Keys#SLEEP_PHOTO_VERSION} tells SystemUI to
 * reload it; {@link Keys#SLEEP_PHOTO_RECIPE} is the recipe it was made with, so a new recipe
 * (an update, or {@link Keys#SLEEP_PHOTO_TUNE}) makes it again from the kept photo.</li>
 * </ul>
 */
final class SleepPhoto {
    private static final String TAG = "HiBreakSleepPhoto";
    static final String STYLE_CLOCK = "clock";
    static final String STYLE_POLAROID = "polaroid";
    /** The style, for SurfaceFlinger's EinkMotion (debug.sf.eink_sleep.clean_photo). */
    static final String PROP_STYLE = "persist.vendor.xrz.hibreak_sleep_style";
    /** Long side of the kept photo: room to zoom in about 1.5x at the panel's resolution. */
    private static final int SOURCE_MAX = 2600;
    /**
     * The print's white frame as shares of the portrait screen's width: the sides and the top,
     * and the deeper bottom edge with the time and the rest. SystemUI's EinkSleepScreen
     * (FRAME_SHARE, BOTTOM_SHARE) draws the same frame: keep them equal.
     */
    static final float FRAME_SHARE = 0.08f;
    static final float BOTTOM_SHARE = 0.19f;
    /** Bumped when the way the photo is made changes: kept photos are made again. */
    private static final int RECIPE_VERSION = 3;

    private SleepPhoto() {}

    static File file(Context context) {
        return new File(context.getFilesDir(), "sleep_photo.png");
    }

    static File sourceFile(Context context) {
        return new File(context.getFilesDir(), "sleep_photo_source.jpg");
    }

    static File newSourceFile(Context context) {
        return new File(context.getFilesDir(), "sleep_photo_source_new.jpg");
    }

    static boolean exists(Context context) {
        return file(context).isFile();
    }

    static String style(ContentResolver cr) {
        String s = Settings.System.getString(cr, Keys.SLEEP_STYLE);
        return STYLE_POLAROID.equals(s) ? STYLE_POLAROID : STYLE_CLOCK;
    }

    /** The portrait screen: width < height. */
    static Point screen(Context context) {
        final Rect r = context.getSystemService(WindowManager.class)
                .getMaximumWindowMetrics().getBounds();
        return new Point(Math.min(r.width(), r.height()), Math.max(r.width(), r.height()));
    }

    /** The print's picture inside its frame on the portrait screen, in pixels. */
    static Point photoArea(Context context) {
        final Point screen = screen(context);
        final int frame = Math.round(screen.x * FRAME_SHARE);
        final int bottom = Math.round(screen.x * BOTTOM_SHARE);
        return new Point(screen.x - 2 * frame, screen.y - frame - bottom);
    }

    /**
     * What part of the kept photo is shown: turned by {@link #rotation} degrees (clockwise, a
     * multiple of 90) and then cut to [left, top, right, bottom], as shares of the turned photo's
     * width and height.
     */
    static final class Crop {
        final int rotation;
        final RectF rect;

        Crop(int rotation, RectF rect) {
            this.rotation = ((rotation % 360) + 360) % 360;
            this.rect = rect;
        }

        String encode() {
            return String.format(Locale.ROOT, "1;%d;%.5f;%.5f;%.5f;%.5f",
                    rotation, rect.left, rect.top, rect.right, rect.bottom);
        }

        static Crop decode(String s) {
            if (s == null) return null;
            try {
                String[] f = s.split(";");
                if (f.length != 6 || !"1".equals(f[0])) return null;
                RectF r = new RectF(parseFinite(f[2]), parseFinite(f[3]),
                        parseFinite(f[4]), parseFinite(f[5]));
                if (!(r.left >= 0 && r.top >= 0 && r.right <= 1.0001f && r.bottom <= 1.0001f
                        && r.width() > 0.01f && r.height() > 0.01f)) {
                    return null;
                }
                return new Crop(Integer.parseInt(f[1]), r);
            } catch (RuntimeException e) {
                return null;
            }
        }

        /** The largest centred crop of the picture's shape. */
        static Crop centred(int rotation, int width, int height, Point screen) {
            final boolean turned = (((rotation % 360) + 360) % 360 / 90) % 2 == 1;
            final float rw = turned ? height : width;
            final float rh = turned ? width : height;
            final float aspect = (float) screen.x / screen.y;
            float cw = rw;
            float ch = rw / aspect;
            if (ch > rh) {
                ch = rh;
                cw = rh * aspect;
            }
            final float l = (rw - cw) / 2f / rw;
            final float t = (rh - ch) / 2f / rh;
            return new Crop(rotation, new RectF(l, t, 1f - l, 1f - t));
        }
    }

    static Crop savedCrop(Context context) {
        return Crop.decode(Settings.System.getString(
                SystemSettingsStore.deviceResolver(context), Keys.SLEEP_PHOTO_CROP));
    }

    /**
     * Reads the picked photo into {@link #newSourceFile}: upright, at most {@link #SOURCE_MAX}
     * pixels on its long side. Blocking: off the main thread. False if it can't be read.
     */
    static boolean importPicked(Context context, Uri uri) {
        final Point screen = photoArea(context);
        Bitmap bitmap;
        try {
            bitmap = ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(context.getContentResolver(), uri),
                    (decoder, info, src) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        final int sw = info.getSize().getWidth();
                        final int sh = info.getSize().getHeight();
                        // Smaller, but never below what fills the picture.
                        final float cover = Math.max((float) screen.x / Math.min(sw, sh),
                                (float) screen.y / Math.max(sw, sh));
                        final float scale = Math.min(1f,
                                Math.max((float) SOURCE_MAX / Math.max(sw, sh), cover));
                        if (scale < 1f) {
                            decoder.setTargetSize(Math.max(1, Math.round(sw * scale)),
                                    Math.max(1, Math.round(sh * scale)));
                        }
                    });
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "can't decode the picked photo", e);
            return false;
        }
        try {
            return write(bitmap, Bitmap.CompressFormat.JPEG, 95, newSourceFile(context));
        } finally {
            bitmap.recycle();
        }
    }

    /**
     * Makes the photo SystemUI shows from {@code source} and {@code crop}, keeps the crop, and
     * tells SystemUI. Blocking: off the main thread. False if it fails.
     */
    static synchronized boolean render(Context context, File source, Crop crop) {
        return render(context, source, crop, null);
    }

    /**
     * Makes the photo SystemUI shows from {@code source} and {@code crop}, optionally commits
     * {@code source} to {@code commitSourceTo}, keeps the crop, and tells SystemUI. Blocking: off
     * the main thread. False if it fails.
     */
    static synchronized boolean render(Context context, File source, Crop crop,
            File commitSourceTo) {
        final Point area = photoArea(context);
        final int w = area.x;
        final int h = area.y;
        final Bitmap photo = BitmapFactory.decodeFile(source.getPath());
        if (photo == null) return false;
        final Recipe recipe = Recipe.current(context);

        // Turn about the origin and move back into positive coordinates, then map the crop onto
        // the picture. A crop of another shape (made for an earlier frame) keeps its centre and
        // gives way on its longer side, so the photo is never stretched.
        final Matrix m = new Matrix();
        m.setRotate(crop.rotation);
        final RectF turned = new RectF(0, 0, photo.getWidth(), photo.getHeight());
        m.mapRect(turned);
        m.postTranslate(-turned.left, -turned.top);
        float cw = crop.rect.width() * turned.width();
        float ch = crop.rect.height() * turned.height();
        final float cx = crop.rect.centerX() * turned.width();
        final float cy = crop.rect.centerY() * turned.height();
        if (cw / ch > (float) w / h) {
            cw = ch * w / h;
        } else {
            ch = cw * h / w;
        }
        m.postTranslate(-(cx - cw / 2f), -(cy - ch / 2f));
        m.postScale(w / cw, h / ch);

        final Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final ColorMatrix grey = new ColorMatrix();
        grey.setSaturation(0f);
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        paint.setColorFilter(new ColorMatrixColorFilter(grey));
        final Canvas canvas = new Canvas(out);
        canvas.drawColor(0xffffffff);
        canvas.drawBitmap(photo, m, paint);
        photo.recycle();
        recipe.apply(out);

        final boolean ok;
        try {
            ok = write(out, Bitmap.CompressFormat.PNG, 100, file(context));
        } finally {
            out.recycle();
        }
        if (!ok) return false;
        if (commitSourceTo != null && !source.renameTo(commitSourceTo)) return false;
        final ContentResolver cr = SystemSettingsStore.deviceResolver(context);
        Settings.System.putString(cr, Keys.SLEEP_PHOTO_CROP, crop.encode());
        Settings.System.putString(cr, Keys.SLEEP_PHOTO_RECIPE, made(recipe, w, h));
        Settings.System.putLong(cr, Keys.SLEEP_PHOTO_VERSION, System.currentTimeMillis());
        return true;
    }

    /**
     * Makes the photo again from the kept one when it was made with another recipe or for
     * another picture size. Blocking: off the main thread.
     */
    static synchronized void renderIfStale(Context context) {
        final File source = sourceFile(context);
        final Crop crop = savedCrop(context);
        if (!source.isFile() || crop == null) return;
        final Recipe recipe = Recipe.current(context);
        final String made = Settings.System.getString(
                SystemSettingsStore.deviceResolver(context), Keys.SLEEP_PHOTO_RECIPE);
        final Point area = photoArea(context);
        final String want = made(recipe, area.x, area.y);
        if (want.equals(made)) return;
        Log.i(TAG, "making the photo again: " + made + " -> " + want);
        render(context, source, crop);
    }

    private static String made(Recipe recipe, int w, int h) {
        return recipe.encode() + ";" + w + "x" + h;
    }

    /**
     * Keeps the sleep screen's style where SurfaceFlinger reads it ({@link #PROP_STYLE}: the
     * Polaroid goes to sleep in 16 greys without a flash, the clock with a clean refresh) and
     * makes the photo again when the recipe changed. Started by {@link PartsApp} (system user).
     */
    static void start(Context context) {
        final Context app = context.getApplicationContext();
        final ContentResolver cr = SystemSettingsStore.deviceResolver(app);
        final Handler handler = new Handler(Looper.getMainLooper());
        final ContentObserver observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                sync(app);
            }
        };
        cr.registerContentObserver(Settings.System.getUriFor(Keys.SLEEP_STYLE), false, observer);
        cr.registerContentObserver(Settings.System.getUriFor(Keys.SLEEP_PHOTO_TUNE), false,
                observer);
        sync(app);
    }

    private static void sync(Context app) {
        final String style = style(SystemSettingsStore.deviceResolver(app));
        if (!style.equals(SystemProperties.get(PROP_STYLE))) {
            SystemProperties.set(PROP_STYLE, style);
        }
        if (STYLE_POLAROID.equals(style)) {
            new Thread(() -> renderIfStale(app), "HiBreakSleepPhoto").start();
        }
    }

    /**
     * How the photo is made for the panel, in greys (0..1):
     * <ol>
     * <li>levels: the darkest and lightest 0.5 % to black and white, by at most
     * {@link #maxGain};</li>
     * <li>tone: a gamma that puts the median at {@link #median}, between 0.5 and 1.4, so a dim
     * photo gets its shadows back (the panel's darkest greys run together) and a bright one
     * keeps its highlights;</li>
     * <li>clarity: {@link #clarity} of the difference from a wide blur (radius about 1.5 % of
     * the width), local contrast that survives the 16 greys;</li>
     * <li>detail: {@link #detail} of the difference from a 1-pixel blur, so edges stay crisp
     * through the panel's dither;</li>
     * <li>panel tone: SurfaceFlinger's e-ink pass puts HD frames on the panel's 16 greys through
     * ((x - 0.04) / (white - 0.04)) ^ gamma16 (debug.sf.eink.gamma16_x100, 2.4, and
     * white16_x1000): a power made for anti-aliased text and UI greys, which turned photos into
     * dark mush (2026-12-09, webcam). The photo is written so that after the pass its greys sit
     * as under a power of {@link #panelGamma} instead.</li>
     * </ol>
     * {@link Keys#SLEEP_PHOTO_TUNE} ("median,clarity,detail,maxGain[,panelGamma]") overrides the
     * defaults.
     */
    static final class Recipe {
        final float median;
        final float clarity;
        final float detail;
        final float maxGain;
        final float panelGamma;
        /** The e-ink pass's HD power and white point, as SurfaceFlinger reads them. */
        final float passGamma;
        final float passWhite;

        Recipe(float median, float clarity, float detail, float maxGain, float panelGamma) {
            this.median = median;
            this.clarity = clarity;
            this.detail = detail;
            this.maxGain = maxGain;
            this.panelGamma = panelGamma;
            passGamma = Math.max(0.1f,
                    SystemProperties.getInt("debug.sf.eink.gamma16_x100", 240) / 100f);
            passWhite = clamp(
                    SystemProperties.getInt("debug.sf.eink.white16_x1000", 995) / 1000f, 0.5f, 1f);
        }

        static Recipe current(Context context) {
            final Recipe def = new Recipe(0.5f, 0.35f, 0.6f, 2.5f, 1.2f);
            final String tune = Settings.System.getString(
                    SystemSettingsStore.deviceResolver(context), Keys.SLEEP_PHOTO_TUNE);
            if (tune == null || tune.isEmpty()) return def;
            try {
                final String[] f = tune.split(",");
                return new Recipe(clamp(parseFinite(f[0]), 0.2f, 0.8f),
                        clamp(parseFinite(f[1]), 0f, 2f),
                        clamp(parseFinite(f[2]), 0f, 3f),
                        clamp(parseFinite(f[3]), 1f, 8f),
                        f.length > 4 ? clamp(parseFinite(f[4]), 0.5f, 3f) : def.panelGamma);
            } catch (RuntimeException e) {
                Log.w(TAG, "bad " + Keys.SLEEP_PHOTO_TUNE + ": " + tune);
                return def;
            }
        }

        String encode() {
            return String.format(Locale.ROOT, "%d;%.3f,%.3f,%.3f,%.3f,%.3f;%.3f,%.3f",
                    RECIPE_VERSION, median, clarity, detail, maxGain, panelGamma, passGamma,
                    passWhite);
        }

        /** Applies the recipe to a grey bitmap, in place. */
        void apply(Bitmap bitmap) {
            final int w = bitmap.getWidth();
            final int h = bitmap.getHeight();
            final int[] px = new int[w * h];
            bitmap.getPixels(px, 0, w, 0, 0, w, h);
            final int[] histogram = new int[256];
            for (int i = 0; i < px.length; i++) {
                histogram[px[i] & 0xff]++;
            }

            // Levels.
            final long clip = (long) px.length / 200;
            int lo = 0;
            for (long n = 0; lo < 255 && (n += histogram[lo]) <= clip; ) lo++;
            int hi = 255;
            for (long n = 0; hi > 0 && (n += histogram[hi]) <= clip; ) hi--;
            float low = lo / 255f;
            float gain = hi - lo >= 8 ? 255f / (hi - lo) : 1f;
            if (gain > maxGain) {
                // Stretch less, around the middle of the used range.
                low = (lo + hi) / 510f - 0.5f / maxGain;
                gain = maxGain;
            }
            final int[] counts = new int[256];
            final float[] toneLut = new float[256];
            for (int g = 0; g < 256; g++) {
                final float s = clamp((g / 255f - low) * gain, 0f, 1f);
                toneLut[g] = s;
                counts[Math.round(s * 255f)] += histogram[g];
            }

            // Tone: the median where it shows.
            int med = 0;
            for (long n = 0; med < 255 && (n += counts[med]) < px.length / 2; ) med++;
            final float m = clamp(med / 255f, 0.02f, 0.98f);
            final float gamma = clamp((float) (Math.log(median) / Math.log(m)), 0.5f, 1.4f);
            for (int g = 0; g < 256; g++) {
                toneLut[g] = (float) Math.pow(toneLut[g], gamma);
            }

            final float[] v = new float[px.length];
            for (int i = 0; i < px.length; i++) {
                v[i] = toneLut[px[i] & 0xff];
            }

            // Clarity, then detail.
            if (clarity > 0f || detail > 0f) {
                final float[] b = new float[v.length];
                final float[] tmp = new float[v.length];
                if (clarity > 0f) {
                    sharpen(v, b, tmp, w, h, Math.max(2, Math.round(w * 0.015f)), clarity);
                }
                if (detail > 0f) {
                    sharpen(v, b, tmp, w, h, 1, detail);
                }
            }

            // Panel tone: x such that the pass's ((x - 0.04) / (white - 0.04)) ^ passGamma is
            // v ^ panelGamma. 0 stays black, 1 white.
            final double e = panelGamma / passGamma;
            final float span = passWhite - 0.04f;
            final int[] outLut = new int[4096];
            for (int j = 0; j < outLut.length; j++) {
                final float t = j / 4095f;
                final float x = t <= 0f ? 0f : t >= 1f ? 1f : 0.04f + span * (float) Math.pow(t, e);
                final int g = Math.round(x * 255f);
                outLut[j] = 0xff000000 | (g << 16) | (g << 8) | g;
            }
            for (int i = 0; i < v.length; i++) {
                px[i] = outLut[Math.round(clamp(v[i], 0f, 1f) * 4095f)];
            }
            bitmap.setPixels(px, 0, w, 0, 0, w, h);
        }

        /** v += amount * (v - blur(v)), the blur three box passes of the given radius. */
        private static void sharpen(float[] v, float[] b, float[] tmp, int w, int h, int radius,
                float amount) {
            System.arraycopy(v, 0, b, 0, v.length);
            for (int pass = 0; pass < 3; pass++) {
                boxRows(b, tmp, w, h, radius);
                boxColumns(tmp, b, w, h, radius);
            }
            for (int i = 0; i < v.length; i++) v[i] += amount * (v[i] - b[i]);
        }

        private static void boxRows(float[] in, float[] out, int w, int h, int r) {
            final float norm = 1f / (2 * r + 1);
            for (int y = 0; y < h; y++) {
                final int o = y * w;
                float sum = 0f;
                for (int k = -r; k <= r; k++) sum += in[o + Math.min(w - 1, Math.max(0, k))];
                for (int x = 0; x < w; x++) {
                    out[o + x] = sum * norm;
                    sum += in[o + Math.min(w - 1, x + r + 1)] - in[o + Math.max(0, x - r)];
                }
            }
        }

        private static void boxColumns(float[] in, float[] out, int w, int h, int r) {
            final float norm = 1f / (2 * r + 1);
            final float[] colSum = new float[w];
            for (int k = -r; k <= r; k++) {
                final int row = Math.min(h - 1, Math.max(0, k)) * w;
                for (int x = 0; x < w; x++) {
                    colSum[x] += in[row + x];
                }
            }
            for (int y = 0; y < h; y++) {
                final int outRow = y * w;
                final int addRow = Math.min(h - 1, y + r + 1) * w;
                final int subRow = Math.max(0, y - r) * w;
                for (int x = 0; x < w; x++) {
                    out[outRow + x] = colSum[x] * norm;
                    colSum[x] += in[addRow + x] - in[subRow + x];
                }
            }
        }
    }

    private static float parseFinite(String s) {
        final float v = Float.parseFloat(s);
        if (!Float.isFinite(v)) throw new NumberFormatException("non-finite float: " + s);
        return v;
    }

    private static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    /** Writes {@code bitmap} to {@code dest} through a temporary file (never half a file). */
    private static boolean write(Bitmap bitmap, Bitmap.CompressFormat format, int quality,
            File dest) {
        final File tmp = new File(dest.getPath() + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            if (!bitmap.compress(format, quality, os)) throw new IOException("compress");
            os.getFD().sync();
        } catch (IOException e) {
            Log.w(TAG, "can't write " + dest.getName(), e);
            tmp.delete();
            return false;
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            return false;
        }
        return true;
    }
}
