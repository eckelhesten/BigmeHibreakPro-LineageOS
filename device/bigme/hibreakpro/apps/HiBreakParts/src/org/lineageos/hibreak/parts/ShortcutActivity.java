/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.PowerManager;

/**
 * "Refresh screen" and "Reading mode on/off" for other apps: Key Mapper (whose double and long
 * presses need the side keys set to "Do nothing"), launcher shortcuts, automation apps.
 *
 * Invisible (Theme.NoDisplay), done in onCreate. Started with ACTION_CREATE_SHORTCUT (a
 * launcher's or Key Mapper's shortcut picker) it only hands back the shortcut. Otherwise it
 * runs the action; apps can also start it by action alone, {@link #ACTION_REFRESH} or
 * {@link #ACTION_TOGGLE_READING}.
 *
 * EinkPolicy ignores these activities when they are briefly on top, so the foreground app's
 * e-ink profile doesn't switch away and back.
 */
public abstract class ShortcutActivity extends Activity {
    static final String ACTION_REFRESH = ReadingToast.PACKAGE + ".action.REFRESH_SCREEN";
    static final String ACTION_TOGGLE_READING = ReadingToast.PACKAGE + ".action.TOGGLE_READING";

    public static class Refresh extends ShortcutActivity {
        public Refresh() {
            super("refresh_screen", ACTION_REFRESH, R.string.tile_refresh,
                    R.drawable.ic_shortcut_refresh);
        }

        @Override
        void run() {
            if (isInteractive()) Eink.fullRefreshAsync();
        }
    }

    public static class Reading extends ShortcutActivity {
        public Reading() {
            super("toggle_reading", ACTION_TOGGLE_READING, R.string.action_eink_mode,
                    R.drawable.ic_shortcut_reading);
        }

        @Override
        void run() {
            // Like the side key: only with the screen on (no switching by a press in a pocket).
            if (!isInteractive()) return;
            ContentResolver cr = SystemSettingsStore.deviceResolver(this);
            boolean reading = Eink.getProfile(cr) != Eink.PROFILE_READING;
            Eink.setProfile(cr, reading ? Eink.PROFILE_READING : Eink.PROFILE_DEFAULT);
            ReadingToast.request(this, reading);
        }
    }

    private final String mId;
    private final String mAction;
    private final int mLabel;
    private final int mIcon;

    ShortcutActivity(String id, String action, int label, int icon) {
        mId = id;
        mAction = action;
        mLabel = label;
        mIcon = icon;
    }

    abstract void run();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        if (Intent.ACTION_CREATE_SHORTCUT.equals(getIntent().getAction())) {
            setResult(RESULT_OK, shortcutResult());
        } else {
            run();
        }
        finish();
    }

    boolean isInteractive() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm == null || pm.isInteractive();
    }

    /**
     * A pinned-shortcut request for current launchers, plus the legacy extras that older
     * pickers (Key Mapper among them) read.
     */
    @SuppressWarnings("deprecation")
    private Intent shortcutResult() {
        Intent target = new Intent(mAction)
                .setComponent(new ComponentName(this, getClass()))
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        String label = getString(mLabel);
        Intent result = null;
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        if (sm != null) {
            try {
                result = sm.createShortcutResultIntent(new ShortcutInfo.Builder(this, mId)
                        .setShortLabel(label)
                        .setIcon(Icon.createWithResource(this, mIcon))
                        .setIntent(target)
                        .build());
            } catch (RuntimeException e) {
                // legacy extras only
            }
        }
        if (result == null) result = new Intent();
        result.putExtra(Intent.EXTRA_SHORTCUT_INTENT, target);
        result.putExtra(Intent.EXTRA_SHORTCUT_NAME, label);
        result.putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                Intent.ShortcutIconResource.fromContext(this, mIcon));
        return result;
    }
}
