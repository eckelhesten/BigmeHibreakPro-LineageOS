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

import java.io.IOException;
import java.io.RandomAccessFile;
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

    private NecIr.Frame mLast;
    private long mLastAt;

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
            reply.writeException(new SecurityException("system_server only"));
            return true;
        }
        int carrier = data.readInt();
        int[] pattern = data.createIntArray();
        transmit(carrier, pattern);
        reply.writeNoException();
        return true;
    }

    private synchronized void transmit(int carrier, int[] pattern) {
        List<NecIr.Frame> decoded = pattern == null ? null : NecIr.decode(pattern);
        if (decoded == null) {
            Log.i(TAG, "not NEC, nothing sent (" + carrier + " Hz, "
                    + (pattern == null ? 0 : pattern.length) + " durations)");
            return;
        }
        long now = SystemClock.uptimeMillis();
        NecIr.Frame last = now - mLastAt <= REPEAT_WINDOW_MS ? mLast : null;
        try (RandomAccessFile f = new RandomAccessFile(DEV, "rw")) {
            for (NecIr.Frame frame : NecIr.toSend(decoded, last)) {
                f.write(NecIr.libraryFrame(frame));
                Log.i(TAG, "sent " + frame);
                SystemClock.sleep(FRAME_GAP_MS);
                mLast = frame;
                mLastAt = SystemClock.uptimeMillis();
            }
        } catch (IOException e) {
            Log.e(TAG, "cannot write " + DEV, e);
        }
    }
}
