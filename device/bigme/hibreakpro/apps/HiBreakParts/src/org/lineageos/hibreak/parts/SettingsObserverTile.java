/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.TileService;

/** Quick settings tile backed by device settings, refreshed when those settings change. */
abstract class SettingsObserverTile extends TileService {
    private final Uri[] mUris;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private ContentResolver mDeviceResolver;
    private boolean mListening;
    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
            onObservedSettingChanged();
        }
    };

    SettingsObserverTile(Uri... uris) {
        mUris = uris;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mDeviceResolver = SystemSettingsStore.deviceResolver(this);
    }

    protected final ContentResolver deviceResolver() {
        if (mDeviceResolver == null) mDeviceResolver = SystemSettingsStore.deviceResolver(this);
        return mDeviceResolver;
    }

    protected final Handler handler() {
        return mHandler;
    }

    @Override
    public void onStartListening() {
        if (!mListening) {
            ContentResolver cr = deviceResolver();
            for (Uri uri : mUris) {
                cr.registerContentObserver(uri, false, mObserver);
            }
            mListening = true;
        }
        refresh();
    }

    @Override
    public void onStopListening() {
        unregisterObserver();
    }

    @Override
    public void onDestroy() {
        unregisterObserver();
        super.onDestroy();
    }

    private void unregisterObserver() {
        if (mListening) {
            deviceResolver().unregisterContentObserver(mObserver);
            mListening = false;
        }
    }

    protected void onObservedSettingChanged() {
        refresh();
    }

    protected abstract void refresh();
}
