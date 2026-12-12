/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.RectF;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * Chooses which part of the sleep screen's photo is shown: the photo, in greys as the panel shows
 * it, under a frame of the print's picture; drag to move, pinch or double-tap to zoom, Turn for
 * 90 degrees. Done makes the sleep screen's photo ({@link SleepPhoto#render}).
 *
 * Opened right after a photo is picked ({@link #EXTRA_NEW}: the photo waits in
 * {@link SleepPhoto#newSourceFile} and replaces the kept one only on Done) or from Adjust photo
 * (the kept photo, starting from the saved crop).
 */
public class SleepPhotoCropActivity extends Activity {
    /** The photo was just picked (newSourceFile). */
    static final String EXTRA_NEW = "new";
    /** Done also sets the sleep screen style to Polaroid. */
    static final String EXTRA_SET_STYLE = "set_style";

    private CropView mCrop;
    private Button mDone;
    private Button mTurn;
    private boolean mNew;
    private boolean mSetStyle;
    private boolean mSaving;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.crop_title);
        mNew = getIntent().getBooleanExtra(EXTRA_NEW, false);
        mSetStyle = getIntent().getBooleanExtra(EXTRA_SET_STYLE, false);

        final int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setOnApplyWindowInsetsListener((v, windowInsets) -> {
            final Insets insets = windowInsets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsets.CONSUMED;
        });

        TextView hint = new TextView(this);
        hint.setText(R.string.crop_hint);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(pad, pad / 2, pad, pad / 2);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        root.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        mCrop = new CropView(this, SleepPhoto.photoArea(this));
        root.addView(mCrop, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(pad, pad / 2, pad, pad);
        mTurn = new Button(this);
        mTurn.setText(R.string.crop_turn);
        mTurn.setOnClickListener(v -> mCrop.turn());
        Button cancel = new Button(this);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(v -> cancel());
        mDone = new Button(this);
        mDone.setText(R.string.crop_done);
        mDone.setOnClickListener(v -> done());
        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        buttons.addView(mTurn, weight);
        buttons.addView(cancel, new LinearLayout.LayoutParams(weight));
        buttons.addView(mDone, new LinearLayout.LayoutParams(weight));
        root.addView(buttons, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        mDone.setEnabled(false);
        mTurn.setEnabled(false);
        final File source = mNew ? SleepPhoto.newSourceFile(this) : SleepPhoto.sourceFile(this);
        final Context app = getApplicationContext();
        new Thread(() -> {
            final Bitmap photo = BitmapFactory.decodeFile(source.getPath());
            SleepPhoto.Crop crop = mNew ? null : SleepPhoto.savedCrop(app);
            if (photo != null && crop == null) {
                crop = SleepPhoto.Crop.centred(0, photo.getWidth(), photo.getHeight(),
                        SleepPhoto.photoArea(app));
            }
            final SleepPhoto.Crop start = crop;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (photo != null) photo.recycle();
                    return;
                }
                if (photo == null) {
                    Toast.makeText(app, R.string.sleep_photo_error, Toast.LENGTH_LONG).show();
                    cancel();
                    return;
                }
                mCrop.setPhoto(photo, start);
                mDone.setEnabled(true);
                mTurn.setEnabled(true);
            });
        }, "HiBreakCropLoad").start();
    }

    @Override
    protected void onDestroy() {
        if (mCrop != null) mCrop.clearPhoto();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        cancel();
    }

    private void cancel() {
        if (mSaving) return;
        if (mNew) SleepPhoto.newSourceFile(this).delete();
        finish();
    }

    private void done() {
        final SleepPhoto.Crop crop = mCrop.crop();
        if (crop == null || mSaving) return;
        mSaving = true;
        mDone.setEnabled(false);
        mTurn.setEnabled(false);
        mDone.setText(R.string.sleep_photo_preparing);
        final Context app = getApplicationContext();
        new Thread(() -> {
            final boolean ok = SleepPhoto.render(app,
                    mNew ? SleepPhoto.newSourceFile(app) : SleepPhoto.sourceFile(app),
                    crop,
                    mNew ? SleepPhoto.sourceFile(app) : null);
            if (ok && mSetStyle) {
                Settings.System.putString(SystemSettingsStore.deviceResolver(app),
                        Keys.SLEEP_STYLE, SleepPhoto.STYLE_POLAROID);
            }
            final boolean saved = ok;
            runOnUiThread(() -> {
                if (!saved) {
                    Toast.makeText(app, R.string.sleep_photo_error, Toast.LENGTH_LONG).show();
                }
                finish();
            });
        }, "HiBreakCropSave").start();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** The photo under a frame of the print's shape; it always covers the frame. */
    static final class CropView extends View {
        private static final float MAX_ZOOM = 6f;
        private final float mAspect;
        private final Paint mPhotoPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint mDimPaint = new Paint();
        private final Paint mFramePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix mTurn = new Matrix();
        private final Matrix mDraw = new Matrix();
        private final RectF mFrame = new RectF();
        private final ScaleGestureDetector mScaleDetector;
        private final GestureDetector mGestures;
        private Bitmap mPhoto;
        private int mRotation;
        // The turned photo's size, and how it sits in the view.
        private float mWidth;
        private float mHeight;
        private float mScale;
        private float mX;
        private float mY;
        private RectF mPending;

        CropView(Context context, Point picture) {
            super(context);
            mAspect = (float) picture.x / picture.y;
            final ColorMatrix grey = new ColorMatrix();
            grey.setSaturation(0f);
            mPhotoPaint.setColorFilter(new ColorMatrixColorFilter(grey));
            mDimPaint.setColor(0x99000000);
            mFramePaint.setStyle(Paint.Style.STROKE);
            mFramePaint.setStrokeWidth(Math.max(2f, 2.5f * getResources().getDisplayMetrics()
                    .density));
            mScaleDetector = new ScaleGestureDetector(context,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScale(ScaleGestureDetector d) {
                            zoom(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                            return true;
                        }
                    });
            mGestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDown(MotionEvent e) {
                    return true;
                }

                @Override
                public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                    mX -= dx;
                    mY -= dy;
                    clamp();
                    invalidate();
                    return true;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    // Closer in, or back to the whole frame once zoomed in.
                    final float min = minScale();
                    zoom(mScale > min * 1.5f ? min / mScale : 2f, e.getX(), e.getY());
                    return true;
                }
            });
        }

        void setPhoto(Bitmap photo, SleepPhoto.Crop crop) {
            mPhoto = photo;
            setTurn(crop.rotation);
            mPending = crop.rect;
            place();
        }

        void clearPhoto() {
            mPhoto = null;
        }

        /** 90 degrees clockwise, the largest centred crop again. */
        void turn() {
            if (mPhoto == null) return;
            final SleepPhoto.Crop c = SleepPhoto.Crop.centred(mRotation + 90, mPhoto.getWidth(),
                    mPhoto.getHeight(), new Point(1000, Math.round(1000 / mAspect)));
            setTurn(c.rotation);
            mPending = c.rect;
            place();
        }

        /** The crop as chosen, or null before the photo is there. */
        SleepPhoto.Crop crop() {
            if (mPhoto == null || mScale <= 0 || mFrame.isEmpty()) return null;
            final RectF r = new RectF(
                    (mFrame.left - mX) / mScale / mWidth, (mFrame.top - mY) / mScale / mHeight,
                    (mFrame.right - mX) / mScale / mWidth, (mFrame.bottom - mY) / mScale / mHeight);
            r.left = Math.max(0f, r.left);
            r.top = Math.max(0f, r.top);
            r.right = Math.min(1f, r.right);
            r.bottom = Math.min(1f, r.bottom);
            return new SleepPhoto.Crop(mRotation, r);
        }

        private void setTurn(int rotation) {
            mRotation = ((rotation % 360) + 360) % 360;
            mTurn.setRotate(mRotation);
            final RectF turned = new RectF(0, 0, mPhoto.getWidth(), mPhoto.getHeight());
            mTurn.mapRect(turned);
            mTurn.postTranslate(-turned.left, -turned.top);
            mWidth = turned.width();
            mHeight = turned.height();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            // Keep the chosen part across a size change.
            final SleepPhoto.Crop current = mPending == null ? crop() : null;
            final float pad = 16 * getResources().getDisplayMetrics().density;
            final float fw = Math.min(w - 2 * pad, (h - 2 * pad) * mAspect);
            final float fh = fw / mAspect;
            mFrame.set((w - fw) / 2f, (h - fh) / 2f, (w + fw) / 2f, (h + fh) / 2f);
            if (current != null) mPending = current.rect;
            place();
        }

        /** Puts the pending crop under the frame once both the photo and the size are known. */
        private void place() {
            if (mPhoto == null || mFrame.isEmpty() || mPending == null) return;
            mScale = mFrame.width() / (mPending.width() * mWidth);
            mX = mFrame.left - mPending.left * mWidth * mScale;
            mY = mFrame.top - mPending.top * mHeight * mScale;
            mPending = null;
            clamp();
            invalidate();
        }

        private float minScale() {
            return Math.max(mFrame.width() / mWidth, mFrame.height() / mHeight);
        }

        private void zoom(float factor, float fx, float fy) {
            if (mPhoto == null) return;
            final float min = minScale();
            final float next = Math.max(min, Math.min(min * MAX_ZOOM, mScale * factor));
            final float f = next / mScale;
            mX = fx - (fx - mX) * f;
            mY = fy - (fy - mY) * f;
            mScale = next;
            clamp();
            invalidate();
        }

        /** Within the zoom range, and always covering the frame. */
        private void clamp() {
            if (mPhoto == null || mFrame.isEmpty()) return;
            final float min = minScale();
            mScale = Math.max(min, Math.min(min * MAX_ZOOM, mScale));
            mX = Math.min(mFrame.left, Math.max(mFrame.right - mWidth * mScale, mX));
            mY = Math.min(mFrame.top, Math.max(mFrame.bottom - mHeight * mScale, mY));
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (mPhoto == null) return false;
            mScaleDetector.onTouchEvent(event);
            if (!mScaleDetector.isInProgress()) mGestures.onTouchEvent(event);
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final boolean night = (getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            canvas.drawColor(night ? Color.BLACK : Color.WHITE);
            if (mPhoto == null || mFrame.isEmpty()) return;
            mDraw.set(mTurn);
            mDraw.postScale(mScale, mScale);
            mDraw.postTranslate(mX, mY);
            canvas.drawBitmap(mPhoto, mDraw, mPhotoPaint);
            // Outside the frame: dimmed, so the frame shows what the sleep screen will.
            final int w = getWidth();
            final int h = getHeight();
            canvas.drawRect(0, 0, w, mFrame.top, mDimPaint);
            canvas.drawRect(0, mFrame.bottom, w, h, mDimPaint);
            canvas.drawRect(0, mFrame.top, mFrame.left, mFrame.bottom, mDimPaint);
            canvas.drawRect(mFrame.right, mFrame.top, w, mFrame.bottom, mDimPaint);
            mFramePaint.setColor(night ? Color.WHITE : Color.BLACK);
            canvas.drawRect(mFrame, mFramePaint);
        }
    }
}
