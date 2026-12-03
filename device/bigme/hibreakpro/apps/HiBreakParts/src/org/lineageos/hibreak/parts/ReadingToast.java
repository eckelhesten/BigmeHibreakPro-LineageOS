/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "Reading mode on/off" after a side key or the Reading shortcut switched the profile.
 *
 * Not a Toast: SystemUI's toast fades in and out, and every step of a fade is a panel update
 * that leaves grey ghosts. This is a small pill drawn the way the e-ink windows are (patch
 * 0005): a solid fill, a 2dp outline, pure black and white, no shadow, no animation. It
 * appears and goes away in one update each.
 *
 * Always shown by the persistent system-user process: KeyHandler (system_server) and the
 * shortcut of any user send {@link #ACTION_SHOW} there. A secure system overlay of the system
 * uid is shown to every user, and above the lock screen.
 */
public final class ReadingToast {
    private static final String TAG = "HiBreakReadingToast";
    static final String PACKAGE = "org.lineageos.hibreak.parts";
    static final String ACTION_SHOW = PACKAGE + ".action.SHOW_READING_TOAST";
    static final String EXTRA_READING = "reading";
    private static final long DURATION_MS = 2000;

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static WindowManager sWindowManager;
    private static View sView;
    private static TextView sText;
    private static BroadcastReceiver sScreenOff;
    private static Context sAppContext;
    private static final Runnable sHide = ReadingToast::hide;

    private ReadingToast() {}

    /** From any process and user (KeyHandler runs in system_server, without our resources). */
    static void request(Context context, boolean reading) {
        Intent intent = new Intent(ACTION_SHOW)
                .setComponent(new ComponentName(PACKAGE, Receiver.class.getName()))
                .putExtra(EXTRA_READING, reading)
                // The background queue can hold a broadcast for seconds behind others.
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        try {
            context.sendBroadcastAsUser(intent, UserHandle.SYSTEM);
        } catch (RuntimeException e) {
            Log.w(TAG, "request failed", e);
        }
    }

    /** Not exported: only the system uid (system_server, this app in any user) can send it. */
    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            show(context.getApplicationContext(), intent.getBooleanExtra(EXTRA_READING, false));
        }
    }

    private static Context currentUserContext(Context context) {
        int userId = ActivityManager.getCurrentUser();
        if (userId == context.getUserId()) return context;
        try {
            return context.createContextAsUser(UserHandle.of(userId), 0);
        } catch (RuntimeException e) {
            return context;
        }
    }

    /** Main thread. A second toggle while it shows changes the text and starts the time again. */
    private static void show(Context context, boolean reading) {
        PowerManager pm = context.getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) return;
        Context uiContext = currentUserContext(context);
        CharSequence text = uiContext.getText(reading ? R.string.toast_reading_on
                : R.string.toast_reading_off);
        sHandler.removeCallbacks(sHide);
        if (sView != null) {
            if (!text.equals(sText.getText())) {
                sText.setText(text);
                sView.announceForAccessibility(text);
            }
            sHandler.postDelayed(sHide, DURATION_MS);
            return;
        }
        try {
            Display display = context.getSystemService(DisplayManager.class)
                    .getDisplay(Display.DEFAULT_DISPLAY);
            Context wc = uiContext.createWindowContext(display,
                    WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY, null);
            sWindowManager = wc.getSystemService(WindowManager.class);
            sView = buildView(wc, text);
            sWindowManager.addView(sView, layoutParams(wc));
        } catch (RuntimeException e) {
            Log.w(TAG, "show failed", e);
            sView = null;
            sText = null;
            sWindowManager = null;
            return;
        }
        sHandler.postDelayed(sHide, DURATION_MS);
        // Never on the sleep screen, which is drawn under every overlay.
        sScreenOff = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                hide();
            }
        };
        sAppContext = context;
        try {
            context.registerReceiver(sScreenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF),
                    Context.RECEIVER_NOT_EXPORTED);
        } catch (RuntimeException e) {
            sScreenOff = null;
            hide();
            return;
        }
        if (pm != null && !pm.isInteractive()) {
            hide();
            return;
        }
        sView.announceForAccessibility(text);
    }

    private static void hide() {
        sHandler.removeCallbacks(sHide);
        if (sView == null) return;
        try {
            sWindowManager.removeViewImmediate(sView);
        } catch (RuntimeException e) {
            Log.w(TAG, "hide failed", e);
        }
        if (sScreenOff != null) {
            try {
                sAppContext.unregisterReceiver(sScreenOff);
            } catch (IllegalArgumentException e) {
                // not registered
            }
            sScreenOff = null;
        }
        sView = null;
        sText = null;
        sWindowManager = null;
    }

    private static View buildView(Context wc, CharSequence text) {
        boolean dark = wc.getResources().getConfiguration().isNightModeActive();
        int fg = dark ? 0xFFFFFFFF : 0xFF000000;
        int bg = dark ? 0xFF000000 : 0xFFFFFFFF;

        GradientDrawable pill = new GradientDrawable();
        pill.setColor(bg);
        pill.setStroke(dp(wc, 2), fg);
        pill.setCornerRadius(dp(wc, 24));

        LinearLayout box = new LinearLayout(wc);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(pill);
        box.setPadding(dp(wc, 16), dp(wc, 10), dp(wc, 20), dp(wc, 10));

        ImageView icon = new ImageView(wc);
        Drawable d = wc.getDrawable(R.drawable.ic_eink_mode).mutate();
        d.setTint(fg);
        icon.setImageDrawable(d);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(wc, 20), dp(wc, 20));
        iconLp.setMarginEnd(dp(wc, 10));
        box.addView(icon, iconLp);

        sText = new TextView(wc);
        sText.setText(text);
        sText.setTextColor(fg);
        sText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        sText.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
        sText.setSingleLine(true);
        sText.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(sText);
        return box;
    }

    private static WindowManager.LayoutParams layoutParams(Context wc) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        // Where a toast sits: centred, above the navigation bar and keyboard.
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(wc, 48);
        lp.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
        lp.windowAnimations = 0;
        lp.setTitle(TAG);
        return lp;
    }

    private static int dp(Context c, float dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                c.getResources().getDisplayMetrics()));
    }
}
