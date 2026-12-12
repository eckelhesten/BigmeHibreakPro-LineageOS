/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.content.Context;
import android.os.Bundle;

import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

/** Picks the app a side key launches; stores "app:<package>". */
public class AppPickerFragment extends PreferenceFragmentCompat {
    static final String ARG_KEY = "key";
    private boolean mPicked;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = requireContext();
        String key = getArguments() != null ? getArguments().getString(ARG_KEY) : null;
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        setPreferenceScreen(screen);
        if (key == null) return;

        AppList.loadAsync(this, "HiBreakAppPicker", apps -> {
            Context prefContext = getPreferenceManager().getContext();
            SystemSettingsStore store = new SystemSettingsStore(
                    prefContext.getApplicationContext());
            for (AppList.App app : apps) {
                Preference pref = new Preference(prefContext);
                pref.setTitle(app.label);
                pref.setIcon(app.icon);
                pref.setPersistent(false);
                pref.setOnPreferenceClickListener(p -> {
                    if (mPicked) return true;
                    mPicked = true;
                    store.putString(key, "app:" + app.packageName);
                    if (isAdded()) getParentFragmentManager().popBackStack();
                    return true;
                });
                screen.addPreference(pref);
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        requireActivity().setTitle(R.string.key_pick_app);
    }
}
