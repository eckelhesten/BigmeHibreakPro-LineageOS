/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.os.Handler;
import android.os.SystemClock;

import java.util.function.IntConsumer;

/**
 * Coalesces warmth slider changes so the setting (and both light channels) is written at most
 * once per {@value #INTERVAL_MS} ms while dragging, then flushed immediately on release.
 */
final class WarmthThrottle {
    private static final long INTERVAL_MS = 80;

    private final Handler mHandler;
    private final IntConsumer mWriter;
    private int mPending = -1;
    private long mLastWrite;
    private final Runnable mFlush = this::writePending;

    WarmthThrottle(Handler handler, IntConsumer writer) {
        mHandler = handler;
        mWriter = writer;
    }

    void schedule(int value) {
        mPending = Math.max(0, Math.min(100, value));
        long wait = mLastWrite + INTERVAL_MS - SystemClock.uptimeMillis();
        mHandler.removeCallbacks(mFlush);
        if (wait <= 0) {
            writePending();
        } else {
            mHandler.postDelayed(mFlush, wait);
        }
    }

    void flush() {
        mHandler.removeCallbacks(mFlush);
        writePending();
    }

    boolean hasPending() {
        return mPending >= 0;
    }

    private void writePending() {
        if (mPending < 0) return;
        int value = mPending;
        mPending = -1;
        mLastWrite = SystemClock.uptimeMillis();
        mWriter.accept(value);
    }
}
