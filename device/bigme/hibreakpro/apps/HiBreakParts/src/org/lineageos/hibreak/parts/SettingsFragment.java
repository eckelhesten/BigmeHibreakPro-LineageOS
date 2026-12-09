/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SeekBarPreference;
import androidx.preference.SwitchPreferenceCompat;

public class SettingsFragment extends PreferenceFragmentCompat {
    private static final String[] KEY_PREFS = {"key_f1", "key_f2"};
    private static final long WARMTH_WRITE_INTERVAL_MS = 80;
    private static final Uri WARMTH_URI = Settings.System.getUriFor(Keys.FRONTLIGHT_WARMTH);

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private SystemSettingsStore mStore;
    private int mPendingWarmth = -1;
    private long mLastWarmthWrite;
    private final Runnable mWriteWarmth = this::flushWarmth;
    /** A picked photo is being read (SleepPhoto.importPicked, off the main thread). */
    private boolean mPreparingPhoto;
    /** Style Photo was chosen without a photo: Photo once one is picked, Clock if cancelled. */
    private boolean mPhotoForStyle;
    private final ActivityResultLauncher<Intent> mPickPhoto = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                final Uri uri = result.getResultCode() == Activity.RESULT_OK
                        && result.getData() != null ? result.getData().getData() : null;
                onPhotoPicked(uri);
            });
    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            if (!isAdded()) return;
            // The warmth slider writes every 80 ms while it is dragged: only the slider then,
            // not all the settings again.
            if (WARMTH_URI.equals(uri)) {
                syncWarmth();
            } else {
                sync();
            }
        }
    };

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        mStore = new SystemSettingsStore(requireContext());
        getPreferenceManager().setPreferenceDataStore(mStore);
        setPreferencesFromResource(R.xml.settings, rootKey);

        SeekBarPreference warmth = findPreference("frontlight_warmth");
        if (warmth != null) {
            warmth.setOnPreferenceChangeListener((p, value) -> {
                scheduleWarmth((Integer) value);
                return true;
            });
        }

        Preference refresh = findPreference("eink_refresh_now");
        if (refresh != null) {
            refresh.setOnPreferenceClickListener(p -> {
                Eink.fullRefreshAsync();
                return true;
            });
        }
        setupTextSwitches();
        setupSleepStyle();
        for (String key : KEY_PREFS) {
            ListPreference pref = findPreference(key);
            if (pref == null) continue;
            // Non-persistent so displaying "app" for a stored "app:<pkg>" never overwrites it.
            pref.setPersistent(false);
            pref.setOnPreferenceChangeListener((p, value) -> {
                String v = (String) value;
                if ("app".equals(v)) {
                    Bundle args = new Bundle();
                    args.putString(AppPickerFragment.ARG_KEY, key);
                    AppPickerFragment picker = new AppPickerFragment();
                    picker.setArguments(args);
                    ((SettingsActivity) requireActivity()).open(picker,
                            getString(R.string.key_pick_app));
                    return false;
                }
                mStore.putString(key, v);
                p.setSummary(describeAction(v));
                return true;
            });
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        for (String key : new String[] {Keys.EINK_PROFILE, Keys.FRONTLIGHT_ENABLED,
                Keys.FRONTLIGHT_WARMTH, Keys.KEY_F1, Keys.KEY_F2, Keys.SLEEP_STYLE}) {
            (SystemSettingsStore.isPerUser(key) ? requireContext().getContentResolver()
                    : SystemSettingsStore.deviceResolver(requireContext()))
                    .registerContentObserver(Settings.System.getUriFor(key), false, mObserver);
        }
        // onResume (always next) syncs.
    }

    @Override
    public void onResume() {
        super.onResume();
        requireActivity().setTitle(R.string.settings_title);
        sync();
    }

    @Override
    public void onPause() {
        flushWarmthNow();
        super.onPause();
    }

    @Override
    public void onStop() {
        flushWarmthNow();
        // Both resolvers share the observer's registrations (one content service).
        requireContext().getContentResolver().unregisterContentObserver(mObserver);
        super.onStop();
    }

    private void scheduleWarmth(int value) {
        mPendingWarmth = Math.max(0, Math.min(100, value));
        long wait = mLastWarmthWrite + WARMTH_WRITE_INTERVAL_MS - SystemClock.uptimeMillis();
        mHandler.removeCallbacks(mWriteWarmth);
        if (wait <= 0) {
            flushWarmth();
        } else {
            mHandler.postDelayed(mWriteWarmth, wait);
        }
    }

    private void flushWarmthNow() {
        mHandler.removeCallbacks(mWriteWarmth);
        flushWarmth();
    }

    private void flushWarmth() {
        if (mPendingWarmth < 0 || !isAdded()) return;
        mStore.putInt("frontlight_warmth", mPendingWarmth);
        mPendingWarmth = -1;
        mLastWarmthWrite = SystemClock.uptimeMillis();
    }

    private void sync() {
        // Sync preferences that may have been changed by QS tiles, side keys, or Android Settings.
        for (String key : KEY_PREFS) {
            ListPreference pref = findPreference(key);
            if (pref == null) continue;
            String def = "key_f1".equals(key) ? Keys.DEFAULT_KEY_F1 : Keys.DEFAULT_KEY_F2;
            String stored = mStore.getString(key, def);
            // Pre-select the "Launch an app..." radio entry when an app:<pkg> action is stored.
            pref.setValue(stored != null && stored.startsWith("app:") ? "app" : stored);
            pref.setSummary(describeAction(stored));
        }
        ListPreference profile = findPreference("eink_profile");
        if (profile != null) {
            profile.setValue(mStore.getString("eink_profile", profile.getValue()));
        }
        SwitchPreferenceCompat fl = findPreference("frontlight_enabled");
        if (fl != null) fl.setChecked(mStore.getBoolean("frontlight_enabled", true));
        syncWarmth();
        ContentResolver cr = requireContext().getContentResolver();
        SwitchPreferenceCompat bold = findPreference("text_bold");
        if (bold != null) {
            bold.setChecked(Settings.Secure.getInt(cr,
                    Settings.Secure.FONT_WEIGHT_ADJUSTMENT, 0) > 0);
        }
        SwitchPreferenceCompat anim = findPreference("no_animations");
        if (anim != null) {
            anim.setChecked(animationsOff(cr));
        }
        syncSleepStyle();
    }

    /**
     * Sleep screen style: Clock or Polaroid. The photo is the device's, like the
     * rest of the sleep screen (SystemUI reads the system user's): only the system user chooses
     * it.
     */
    private void setupSleepStyle() {
        ListPreference style = findPreference("sleep_style");
        Preference photo = findPreference("sleep_photo");
        if (style == null || photo == null) return;
        if (requireContext().getUserId() != UserHandle.USER_SYSTEM) {
            style.setVisible(false);
            photo.setVisible(false);
            return;
        }
        style.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
        style.setOnPreferenceChangeListener((p, value) -> {
            if (SleepPhoto.STYLE_POLAROID.equals(value) && !SleepPhoto.exists(requireContext())) {
                // Photo once a photo is ready; the list keeps showing Clock until then.
                mPhotoForStyle = true;
                pickPhoto();
                return false;
            }
            mStore.putString("sleep_style", (String) value);
            syncSleepStyle();
            return true;
        });
        photo.setOnPreferenceClickListener(p -> {
            mPhotoForStyle = false;
            pickPhoto();
            return true;
        });
        Preference adjust = findPreference("sleep_photo_adjust");
        if (adjust != null) {
            adjust.setOnPreferenceClickListener(p -> {
                startActivity(new Intent(requireContext(), SleepPhotoCropActivity.class));
                return true;
            });
        }
    }

    private void syncSleepStyle() {
        ListPreference style = findPreference("sleep_style");
        Preference photo = findPreference("sleep_photo");
        Preference adjust = findPreference("sleep_photo_adjust");
        if (style == null || photo == null || !style.isVisible()) return;
        final Context context = requireContext();
        final boolean isPolaroid = SleepPhoto.STYLE_POLAROID.equals(
                SleepPhoto.style(SystemSettingsStore.deviceResolver(context)));
        style.setValue(isPolaroid ? SleepPhoto.STYLE_POLAROID : SleepPhoto.STYLE_CLOCK);
        photo.setVisible(isPolaroid);
        photo.setEnabled(!mPreparingPhoto);
        photo.setSummary(mPreparingPhoto ? R.string.sleep_photo_preparing
                : SleepPhoto.exists(context) ? R.string.sleep_photo_change
                : R.string.sleep_photo_choose);
        if (adjust != null) {
            adjust.setVisible(isPolaroid && SleepPhoto.sourceFile(context).isFile());
            adjust.setEnabled(!mPreparingPhoto);
        }
    }

    private void pickPhoto() {
        // The system photo picker; a document picker where there is none.
        Intent intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
        if (intent.resolveActivity(requireContext().getPackageManager()) == null) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*");
        }
        try {
            mPickPhoto.launch(intent);
        } catch (ActivityNotFoundException e) {
            mPhotoForStyle = false;
            Toast.makeText(requireContext(), R.string.sleep_photo_error, Toast.LENGTH_LONG).show();
        }
    }

    private void onPhotoPicked(Uri uri) {
        final boolean forStyle = mPhotoForStyle;
        mPhotoForStyle = false;
        if (uri == null) {
            // Cancelled: the style stays as it was.
            if (isAdded()) syncSleepStyle();
            return;
        }
        final Context app = requireContext().getApplicationContext();
        // The picker's grant lasts while this activity lives: read the photo now, then choose
        // its crop (the crop screen sets the style to Photo on Done if that is what was asked).
        final Context reader = requireContext();
        mPreparingPhoto = true;
        syncSleepStyle();
        new Thread(() -> {
            final boolean ok = SleepPhoto.importPicked(reader, uri);
            mHandler.post(() -> {
                mPreparingPhoto = false;
                if (!ok) {
                    Toast.makeText(app, R.string.sleep_photo_error, Toast.LENGTH_LONG).show();
                } else if (isAdded()) {
                    startActivity(new Intent(requireContext(), SleepPhotoCropActivity.class)
                            .putExtra(SleepPhotoCropActivity.EXTRA_NEW, true)
                            .putExtra(SleepPhotoCropActivity.EXTRA_SET_STYLE, forStyle));
                } else {
                    SleepPhoto.newSourceFile(app).delete();
                }
                if (isAdded()) syncSleepStyle();
            });
        }, "HiBreakSleepPhoto").start();
    }

    private void syncWarmth() {
        SeekBarPreference warmth = findPreference("frontlight_warmth");
        if (warmth != null && mPendingWarmth < 0) {
            warmth.setValue(mStore.getInt("frontlight_warmth", Keys.DEFAULT_WARMTH));
        }
    }

    /** Switches backed by the standard Android settings (Accessibility / developer options). */
    private void setupTextSwitches() {
        ContentResolver cr = requireContext().getContentResolver();
        SwitchPreferenceCompat bold = findPreference("text_bold");
        if (bold != null) {
            bold.setChecked(Settings.Secure.getInt(cr,
                    Settings.Secure.FONT_WEIGHT_ADJUSTMENT, 0) > 0);
            bold.setOnPreferenceChangeListener((p, v) -> Settings.Secure.putInt(cr,
                    Settings.Secure.FONT_WEIGHT_ADJUSTMENT,
                    (Boolean) v ? Defaults.BOLD_WEIGHT_ADJUSTMENT : 0));
        }
        SwitchPreferenceCompat anim = findPreference("no_animations");
        if (anim != null) {
            anim.setChecked(animationsOff(cr));
            anim.setOnPreferenceChangeListener((p, v) -> {
                float scale = (Boolean) v ? 0f : 1f;
                return Settings.Global.putFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
                        && Settings.Global.putFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE,
                                scale)
                        && Settings.Global.putFloat(cr,
                                Settings.Global.TRANSITION_ANIMATION_SCALE, scale);
            });
        }
    }

    /** All three scales at 0, as the switch sets them (developer options set them one by one). */
    private static boolean animationsOff(ContentResolver cr) {
        return Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
                && Settings.Global.getFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 1f) == 0f
                && Settings.Global.getFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
                        == 0f;
    }

    private CharSequence describeAction(String value) {
        if (value == null) return null;
        if (value.startsWith("app:")) {
            return getString(R.string.action_app_named,
                    AppList.label(requireContext(), value.substring(4)));
        }
        String[] values = getResources().getStringArray(R.array.key_action_values);
        String[] entries = getResources().getStringArray(R.array.key_action_entries);
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) return entries[i];
        }
        return value;
    }
}
