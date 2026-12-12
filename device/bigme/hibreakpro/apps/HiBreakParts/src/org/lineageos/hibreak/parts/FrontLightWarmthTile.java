/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.app.AlertDialog;
import android.content.Context;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/** Opens a warmth slider in the quick settings panel. Long-press opens the settings page. */
public class FrontLightWarmthTile extends SettingsObserverTile {
    private boolean mDragging;
    private AlertDialog mDialog;
    private final WarmthThrottle mWarmth = new WarmthThrottle(handler(),
            v -> Settings.System.putInt(deviceResolver(), Keys.FRONTLIGHT_WARMTH, v));

    public FrontLightWarmthTile() {
        super(Settings.System.getUriFor(Keys.FRONTLIGHT_WARMTH),
                Settings.System.getUriFor(Keys.FRONTLIGHT_ENABLED));
    }

    @Override
    protected void onObservedSettingChanged() {
        if (!mDragging) refresh();
    }

    private int currentWarmth() {
        int w = Settings.System.getInt(deviceResolver(), Keys.FRONTLIGHT_WARMTH,
                Keys.DEFAULT_WARMTH);
        return Math.max(0, Math.min(100, w));
    }

    @Override
    public void onClick() {
        int current = currentWarmth();
        boolean enabled = Settings.System.getInt(deviceResolver(),
                Keys.FRONTLIGHT_ENABLED, 1) != 0;
        Context dialogContext = new ContextThemeWrapper(this,
                android.R.style.Theme_DeviceDefault_Dialog_Alert);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);

        LinearLayout box = new LinearLayout(dialogContext);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        if (!enabled) {
            Switch toggle = new Switch(dialogContext);
            toggle.setText(R.string.frontlight_enabled);
            toggle.setChecked(false);
            toggle.setPadding(0, 0, 0, pad / 2);
            toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                Settings.System.putInt(deviceResolver(), Keys.FRONTLIGHT_ENABLED,
                        isChecked ? 1 : 0);
                refresh();
            });
            box.addView(toggle);
        }

        TextView label = new TextView(dialogContext);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setText(getString(R.string.warmth_value, current));
        box.addView(label);

        SeekBar bar = new SeekBar(dialogContext);
        bar.setMax(100);
        bar.setProgress(current);
        bar.setPadding(0, pad / 2, 0, pad / 2);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                label.setText(getString(R.string.warmth_value, progress));
                mWarmth.schedule(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                mDragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mWarmth.flush(); // the value where the finger let go
                mDragging = false;
                refresh();
            }
        });
        box.addView(bar);

        AlertDialog dialog = new AlertDialog.Builder(dialogContext)
                .setTitle(R.string.tile_warmth)
                .setView(box)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (mDialog != dialog) return;
            mDialog = null;
            mWarmth.flush();
            mDragging = false;
            refresh();
        });
        if (mDialog != null) mDialog.dismiss();
        mDialog = dialog;
        showDialog(dialog);
    }

    @Override
    public void onDestroy() {
        if (mDialog != null) {
            mDialog.dismiss();
            mDialog = null;
        }
        mWarmth.flush();
        mDragging = false;
        super.onDestroy();
    }

    @Override
    protected void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = Settings.System.getInt(deviceResolver(),
                Keys.FRONTLIGHT_ENABLED, 1) != 0;
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(getString(R.string.warmth_value, currentWarmth()));
        tile.updateTile();
    }
}
