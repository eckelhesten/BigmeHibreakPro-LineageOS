/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import android.os.Binder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * IR blaster: the "hibreak_ir" service ConsumerIrService hands every transmit() call to
 * (frameworks/base 0031, ro.consumerir.transmitter). The emitter is a Hongxin HXD019 chip on
 * /dev/ctrl that ignores raw timings but sends NEC from a 12-byte library frame, so NEC patterns
 * are decoded and sent as that frame (NecIr); anything else is dropped. Only system_server may
 * call it; sepolicy ir.te lets system_server find it.
 */
final class IrTransmitter extends Binder {
    private static final String TAG = "HiBreakIr";
    private static final String SERVICE = "hibreak_ir";
    private static final String DESCRIPTOR = "android.hardware.IConsumerIrTransmitter";
    private static final String DEV = "/dev/ctrl";
    // A write takes ~45 ms (driver wake-up + I2C); the chip then needs ~70 ms to send the frame.
    // Frames 170 ms apart were all received (IR lab, LG TV).
    private static final long FRAME_GAP_MS = 120;
    // Repeat codes only re-send the last frame if it was sent this recently (a held key).
    private static final long REPEAT_WINDOW_MS = 1000;
    // Bound worst-case Binder hold time while ConsumerIrService holds mHalLock.
    private static final int MAX_PATTERN_LEN = 4096;
    private static final int MAX_FRAMES = 12;

    private NecIr.Frame mLast;
    private long mLastAt;
    private long mNextSendAt;

    static void register() {
        try {
            ServiceManager.addService(SERVICE, new IrTransmitter());
        } catch (RuntimeException e) {
            Log.e(TAG, "cannot register " + SERVICE, e);
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
        data.enforceInterface(DESCRIPTOR);
        if (Binder.getCallingUid() != Process.SYSTEM_UID) {
            if (reply != null) reply.writeException(new SecurityException("system_server only"));
            return true;
        }
        int carrier = data.readInt();
        int[] pattern = data.createIntArray();
        transmit(carrier, pattern);
        if (reply != null) reply.writeNoException();
        return true;
    }

    private synchronized void transmit(int carrier, int[] pattern) {
        if (pattern == null || pattern.length == 0 || pattern.length > MAX_PATTERN_LEN) {
            Log.i(TAG, "ignored pattern (" + carrier + " Hz, "
                    + (pattern == null ? 0 : pattern.length) + " durations)");
            return;
        }
        List<NecIr.Frame> decoded = NecIr.decode(pattern);
        if (decoded == null) {
            Log.i(TAG, "not NEC, nothing sent (" + carrier + " Hz, "
                    + pattern.length + " durations)");
            return;
        }
        if (carrier < 34000 || carrier > 42000) {
            Log.w(TAG, "unusual NEC carrier " + carrier + " Hz; chip sends at 38 kHz");
        }
        long now = SystemClock.uptimeMillis();
        NecIr.Frame last = now - mLastAt <= REPEAT_WINDOW_MS ? mLast : null;
        List<NecIr.Frame> frames = NecIr.toSend(decoded, last);
        if (frames.isEmpty()) return;
        if (frames.size() > MAX_FRAMES) {
            Log.w(TAG, "truncating " + frames.size() + " NEC frames to " + MAX_FRAMES);
            frames = frames.subList(0, MAX_FRAMES);
        }
        try (FileOutputStream f = new FileOutputStream(DEV)) {
            for (NecIr.Frame frame : frames) {
                long wait = mNextSendAt - SystemClock.uptimeMillis();
                if (wait > 0) SystemClock.sleep(wait);
                f.write(NecIr.libraryFrame(frame));
                long sentAt = SystemClock.uptimeMillis();
                mLast = frame;
                mLastAt = sentAt;
                mNextSendAt = sentAt + FRAME_GAP_MS;
                Log.i(TAG, "sent " + frame);
            }
        } catch (IOException e) {
            Log.e(TAG, "cannot write " + DEV, e);
        }
    }
}
