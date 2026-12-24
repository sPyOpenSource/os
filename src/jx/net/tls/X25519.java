package jx.net.tls;

/**
 * Elliptic curve Diffie-Hellman on Curve25519 (RFC 7748) with int arithmetic only.
 *
 * A number modulo p = 2^255 - 19 is 32 limbs of 8 bits, little endian, as in the wire format.
 * Products of two limbs are 16 bits and a column of 32 of them stays far below 2^31, so no long
 * is needed. Limbs may be a little negative or above 255 between the operations; the carry
 * brings them back, 2^256 = 38 (mod p) folds the top carry into the bottom.
 */
public final class X25519 {

    public static final int LENGTH = 32;

    /** 4p = 2^257 - 76, as limbs: a - b + 4p is positive for the a and b used here */
    private static final int[] FOUR_P = new int[32];
    /** p, for the final reduction */
    private static final int[] P = new int[32];
    /** (A - 2) / 4 = 121665 */
    private static final int[] A24 = new int[32];

    static {
        FOUR_P[0] = 180;
        for (int i = 1; i < 31; i++) {
            FOUR_P[i] = 255;
        }
        FOUR_P[31] = 511;
        P[0] = 0xed;
        for (int i = 1; i < 31; i++) {
            P[i] = 0xff;
        }
        P[31] = 0x7f;
        A24[0] = 0x41;
        A24[1] = 0xdb;
        A24[2] = 0x01;
    }

    private X25519() {
    }

    /** The public key of a private key: scalar * 9
     * @param privateKey
     * @return  */
    public static byte[] publicKey(byte[] privateKey) {
        final byte[] base = new byte[32];
        base[0] = 9;
        return scalarMult(privateKey, base);
    }

    /** The shared secret, scalar * u; null if it is all zeros (a bad point)
     * @param privateKey
     * @param peerPublic
     * @return  */
    public static byte[] sharedSecret(byte[] privateKey, byte[] peerPublic) {
        final byte[] s = scalarMult(privateKey, peerPublic);
        int any = 0;
        for (int i = 0; i < 32; i++) {
            any |= s[i];
        }
        return any == 0 ? null : s;
    }

    public static byte[] scalarMult(byte[] scalar, byte[] point) {
        final byte[] k = Bytes.copy(scalar, 0, 32);
        k[0] &= (byte) 248;
        k[31] &= 127;
        k[31] |= 64;

        final int[] x1 = new int[32];
        for (int i = 0; i < 32; i++) {
            x1[i] = point[i] & 0xff;
        }
        x1[31] &= 0x7f;

        final int[] x2 = new int[32];
        final int[] z2 = new int[32];
        final int[] x3 = new int[32];
        final int[] z3 = new int[32];
        final int[] a = new int[32];
        final int[] aa = new int[32];
        final int[] b = new int[32];
        final int[] bb = new int[32];
        final int[] e = new int[32];
        final int[] c = new int[32];
        final int[] d = new int[32];
        final int[] da = new int[32];
        final int[] cb = new int[32];
        final int[] t = new int[63];
        x2[0] = 1;
        System.arraycopy(x1, 0, x3, 0, 32);
        z3[0] = 1;

        int swap = 0;
        for (int pos = 254; pos >= 0; pos--) {
            final int bit = (k[pos >> 3] >> (pos & 7)) & 1;
            swap ^= bit;
            cswap(swap, x2, x3);
            cswap(swap, z2, z3);
            swap = bit;

            add(a, x2, z2);
            mul(aa, a, a, t);
            sub(b, x2, z2);
            mul(bb, b, b, t);
            sub(e, aa, bb);
            add(c, x3, z3);
            sub(d, x3, z3);
            mul(da, d, a, t);
            mul(cb, c, b, t);
            add(x3, da, cb);
            mul(x3, x3, x3, t);
            sub(z3, da, cb);
            mul(z3, z3, z3, t);
            mul(z3, z3, x1, t);
            mul(x2, aa, bb, t);
            mul(z2, A24, e, t);
            add(z2, z2, aa);
            mul(z2, z2, e, t);
        }
        cswap(swap, x2, x3);
        cswap(swap, z2, z3);

        invert(z2, z2, t);
        mul(x2, x2, z2, t);
        return pack(x2);
    }

    /** Swaps a and b if swap is 1, the same steps either way */
    private static void cswap(int swap, int[] a, int[] b) {
        final int mask = -swap;
        for (int i = 0; i < 32; i++) {
            final int x = mask & (a[i] ^ b[i]);
            a[i] ^= x;
            b[i] ^= x;
        }
    }

    private static void carry(int[] o) {
        for (int i = 0; i < 32; i++) {
            final int c = o[i] >> 8;
            o[i] &= 0xff;
            if (i < 31) {
                o[i + 1] += c;
            } else {
                o[0] += 38 * c;
            }
        }
    }

    private static void add(int[] o, int[] a, int[] b) {
        for (int i = 0; i < 32; i++) {
            o[i] = a[i] + b[i];
        }
        carry(o);
    }

    private static void sub(int[] o, int[] a, int[] b) {
        for (int i = 0; i < 32; i++) {
            o[i] = a[i] - b[i] + FOUR_P[i];
        }
        carry(o);
        carry(o);
    }

    /** o = a * b; o may be a or b. t is scratch space of 63 ints */
    private static void mul(int[] o, int[] a, int[] b, int[] t) {
        for (int i = 0; i < 63; i++) {
            t[i] = 0;
        }
        for (int i = 0; i < 32; i++) {
            final int ai = a[i];
            for (int j = 0; j < 32; j++) {
                t[i + j] += ai * b[j];
            }
        }
        for (int i = 0; i < 31; i++) {
            t[i] += 38 * t[i + 32];
        }
        // t[31] may be large: carry before folding the column above it
        System.arraycopy(t, 0, o, 0, 32);
        carry(o);
        carry(o);
    }

    /** o = i^(p - 2) = 1 / i */
    private static void invert(int[] o, int[] in, int[] t) {
        final int[] c = new int[32];
        System.arraycopy(in, 0, c, 0, 32);
        for (int a = 253; a >= 0; a--) {
            mul(c, c, c, t);
            if (a != 2 && a != 4) {
                mul(c, c, in, t);
            }
        }
        System.arraycopy(c, 0, o, 0, 32);
    }

    /** The canonical number below p, as 32 bytes */
    private static byte[] pack(int[] n) {
        final int[] o = new int[32];
        System.arraycopy(n, 0, o, 0, 32);
        for (int i = 0; i < 4; i++) {
            carry(o);
        }
        final int[] m = new int[32];
        for (int round = 0; round < 2; round++) {
            int borrow = 0;
            for (int i = 0; i < 32; i++) {
                final int v = o[i] - P[i] - borrow;
                borrow = (v >> 8) & 1;
                m[i] = v & 0xff;
            }
            if (borrow == 0) {
                System.arraycopy(m, 0, o, 0, 32);
            }
        }
        final byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            out[i] = (byte) o[i];
        }
        return out;
    }
}
