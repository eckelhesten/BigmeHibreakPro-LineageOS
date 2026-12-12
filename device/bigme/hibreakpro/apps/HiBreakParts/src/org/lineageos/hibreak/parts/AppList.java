/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;

import androidx.fragment.app.Fragment;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Launchable apps, sorted by label. */
final class AppList {
    static final class App {
        final String packageName;
        final CharSequence label;
        final Drawable icon;

        App(String packageName, CharSequence label, Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }

    private AppList() {}

    static List<App> launchable(Context context) {
        PackageManager pm = context.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<App> apps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (!seen.add(pkg)) continue;
            CharSequence label = ri.activityInfo.applicationInfo != null
                    ? pm.getApplicationLabel(ri.activityInfo.applicationInfo)
                    : ri.loadLabel(pm);
            Drawable icon = ri.activityInfo.applicationInfo != null
                    ? pm.getApplicationIcon(ri.activityInfo.applicationInfo)
                    : ri.loadIcon(pm);
            apps.add(new App(pkg, label, icon));
        }
        Collator collator = Collator.getInstance();
        apps.sort((a, b) -> collator.compare(a.label.toString(), b.label.toString()));
        return apps;
    }

    static void loadAsync(Fragment fragment, String threadName, Consumer<List<App>> onLoaded) {
        Context appContext = fragment.requireContext().getApplicationContext();
        new Thread(() -> {
            List<App> apps = launchable(appContext);
            Activity activity = fragment.getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> {
                if (!fragment.isAdded() || fragment.getContext() == null
                        || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                onLoaded.accept(apps);
            });
        }, threadName).start();
    }

    static CharSequence label(Context context, String pkg) {
        PackageManager pm = context.getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }
}
