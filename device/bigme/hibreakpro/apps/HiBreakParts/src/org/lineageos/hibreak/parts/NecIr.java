/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.hibreak.parts;

import java.util.ArrayList;
import java.util.List;

/**
 * ConsumerIr raw pattern -> HXD019 NEC library frames.
 *
 * The HXD019 chip behind /dev/ctrl ignores raw-timing sends but transmits its built-in protocols
 * from a 12-byte "library" frame. Format 01 is NEC: 30 00 01 c0 c1 a0 a1 00 00 sum1 extra sum2,
 * with the four NEC bytes in air order (command, command', address, address'). So an app's raw
 * pattern (microseconds, mark first) is decoded back into NEC bytes and sent as that frame.
 */
final class NecIr {
    private NecIr() {}

    /** One NEC frame in air order; repeat = the 9 ms / 2.25 ms "key held" code. */
    public static final class Frame {
        public final int a0, a1, c0, c1;
        public final boolean repeat;

        Frame(int a0, int a1, int c0, int c1, boolean repeat) {
            this.a0 = a0; this.a1 = a1; this.c0 = c0; this.c1 = c1; this.repeat = repeat;
        }

        @Override
        public String toString() {
            return repeat ? "NEC repeat" : String.format("NEC %02x %02x %02x %02x", a0, a1, c0, c1);
        }
    }

    private static boolean in(int v, int lo, int hi) {
        return v >= lo && v <= hi;
    }

    // Tolerances are wide on purpose: app databases carry timings from many remotes, some in
    // carrier-rounded units. NEC: 9000/4500 leader, 9000/2250 repeat, 560 mark, 560/1690 spaces.
    private static boolean leaderMark(int v) { return in(v, 7000, 11000); }
    private static boolean leaderSpace(int v) { return in(v, 3600, 5500); }
    private static boolean repeatSpace(int v) { return in(v, 1800, 2800); }
    private static boolean bitMark(int v) { return in(v, 300, 900); }
    private static boolean zeroSpace(int v) { return in(v, 300, 900); }
    private static boolean oneSpace(int v) { return in(v, 1200, 2200); }

    /**
     * Every NEC frame and repeat code in the pattern, in order. Returns null if anything in the
     * pattern is not NEC (another protocol), so nothing half-understood is sent.
     */
    public static List<Frame> decode(int[] p) {
        List<Frame> out = new ArrayList<>();
        int i = 0;
        while (i < p.length) {
            if (i + 1 >= p.length || !leaderMark(p[i])) return null;
            if (repeatSpace(p[i + 1])) {
                if (i + 2 >= p.length || !bitMark(p[i + 2])) return null;
                out.add(new Frame(0, 0, 0, 0, true));
                i += 3;
            } else if (leaderSpace(p[i + 1])) {
                // 32 bits, LSB first, then the stop mark: 2 + 64 + 1 entries.
                if (i + 2 + 64 >= p.length) return null;
                int[] b = new int[4];
                for (int bit = 0; bit < 32; bit++) {
                    int m = p[i + 2 + 2 * bit], s = p[i + 3 + 2 * bit];
                    if (!bitMark(m)) return null;
                    if (oneSpace(s)) b[bit / 8] |= 1 << (bit % 8);
                    else if (!zeroSpace(s)) return null;
                }
                if (!bitMark(p[i + 66])) return null;
                out.add(new Frame(b[0], b[1], b[2], b[3], false));
                i += 67;
            } else {
                return null;
            }
            // Trailing gap before the next frame, or a final padding space at the end.
            if (i < p.length) {
                if (i + 1 < p.length ? p[i] < 5000 : p[i] <= 0) return null;
                i++;
            }
        }
        return out.isEmpty() ? null : out;
    }

    /**
     * What to put on the air for one transmit() call. The chip sends whole frames only, never a
     * bare repeat code, so: every full frame in the pattern is sent; repeat codes that follow a
     * frame in the same pattern are dropped (sending them as full frames would turn one press
     * into several); a pattern of repeat codes only (an app re-sending while a key is held)
     * sends the last full frame once more.
     */
    public static List<Frame> toSend(List<Frame> decoded, Frame last) {
        List<Frame> out = new ArrayList<>();
        for (Frame f : decoded) if (!f.repeat) out.add(f);
        if (out.isEmpty() && last != null) out.add(last);
        return out;
    }

    /** The 12-byte library frame for one NEC frame (format 01; extra byte 00). */
    public static byte[] libraryFrame(Frame f) {
        int[] v = {0x30, 0x00, 0x01, f.c0, f.c1, f.a0, f.a1, 0x00, 0x00, 0, 0x00, 0};
        int s1 = 0x30;
        for (int k = 2; k <= 8; k++) s1 += v[k];
        v[9] = s1 & 0xff;
        int s2 = 0x30;
        for (int k = 2; k <= 10; k++) s2 += v[k];
        v[11] = s2 & 0xff;
        byte[] b = new byte[12];
        for (int k = 0; k < 12; k++) b[k] = (byte) v[k];
        return b;
    }
}
