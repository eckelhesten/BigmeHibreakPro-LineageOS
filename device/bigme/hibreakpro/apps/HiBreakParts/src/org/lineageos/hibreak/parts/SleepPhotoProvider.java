/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Hands the sleep screen's photo ({@link SleepPhoto}) to SystemUI, read-only:
 * content://org.lineageos.hibreak.parts.sleepphoto/photo. Only callers signed with the platform
 * key (SystemUI) get it; the file stays in this app's storage, SystemUI reads the open file
 * (allowed for system_app_data_file).
 */
public class SleepPhotoProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new SecurityException("read only");
        final int caller = Binder.getCallingUid();
        if (caller != Process.myUid() && getContext().getPackageManager()
                .checkSignatures(caller, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("not signed with the platform key");
        }
        if (!"/photo".equals(uri.getPath())) throw new FileNotFoundException(uri.toString());
        final File file = SleepPhoto.file(getContext());
        if (!file.isFile()) throw new FileNotFoundException("no photo");
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "image/png";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
            String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
