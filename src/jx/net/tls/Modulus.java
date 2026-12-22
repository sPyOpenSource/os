package jx.net.tls;

/**
 * Arithmetic modulo an odd number of 256 bits, in Montgomery form, with int arithmetic only.
 *
 * A number is 22 limbs of 12 bits, little endian. A product of two limbs has 24 bits and a column
 * collects at most 44 of them, so nothing overflows. The Montgomery factor R is 2^264. The steps
 * do not depend on the values, except in {@link #invert}, whose exponent is not a secret.
 */
final class Modulus {

    static final int LIMBS = 22;
    private static final int BITS = 12;
    private static final int MASK = 0xfff;

    private final int[] m;
    /** -1 / m modulo 2^12 */
    private final int factor;
    /** R modulo m: the number 1 in Montgomery form */
    final int[] one;
    /** R * R modulo m, to get into Montgomery form */
    private final int[] square;
    private final byte[] bytes;

    Modulus(byte[] modulus) {
        bytes = modulus;
        m = limbs(modulus);
        // Newton: each step doubles the number of correct bits
        int inverse = 1;
        for (int i = 0; i < 4; i++) {
            inverse = (inverse * (2 - m[0] * inverse)) & MASK;
        }
        factor = (-inverse) & MASK;
        final int[] x = new int[LIMBS];
        x[0] = 1;
        for (int i = 0; i < LIMBS * BITS; i++) {
            add(x, x, x);
        }
        one = copy(x);
        for (int i = 0; i < LIMBS * BITS; i++) {
            add(x, x, x);
        }
        square = x;
    }

    static int[] copy(int[] a) {
        final int[] r = new int[LIMBS];
        System.arraycopy(a, 0, r, 0, LIMBS);
        return r;
    }

    /** 32 big endian bytes as limbs, not reduced and not in Montgomery form */
    static int[] limbs(byte[] b) {
        final int[] r = new int[LIMBS];
        for (int i = 0; i < 256; i++) {
            final int bit = (b[31 - (i >> 3)] >> (i & 7)) & 1;
            r[i / BITS] |= bit << (i % BITS);
        }
        return r;
    }

    private static byte[] toBytes(int[] a) {
        final byte[] b = new byte[32];
        for (int i = 0; i < 256; i++) {
            final int bit = (a[i / BITS] >> (i % BITS)) & 1;
            b[31 - (i >> 3)] |= (byte) (bit << (i & 7));
        }
        return b;
    }

    /** The number, reduced, in Montgomery form */
    int[] enter(byte[] b) {
        final int[] r = limbs(b);
        reduce(r);
        mul(r, r, square);
        return r;
    }

    /** From Montgomery form to 32 big endian bytes */
    byte[] leave(int[] a) {
        final int[] plain = new int[LIMBS];
        plain[0] = 1;
        mul(plain, a, plain);
        return toBytes(plain);
    }

    /** Is the number of 32 bytes in 1 .. m - 1? */
    boolean inRange(byte[] b) {
        int any = 0;
        int borrow = 0;
        for (int i = 31; i >= 0; i--) {
            any |= b[i];
            borrow = (((b[i] & 0xff) - (bytes[i] & 0xff) - borrow) >> 8) & 1;
        }
        return any != 0 && borrow == 1;
    }

    static boolean isZero(int[] a) {
        int any = 0;
        for (int i = 0; i < LIMBS; i++) {
            any |= a[i];
        }
        return any == 0;
    }

    static boolean equal(int[] a, int[] b) {
        int diff = 0;
        for (int i = 0; i < LIMBS; i++) {
            diff |= a[i] ^ b[i];
        }
        return diff == 0;
    }

    /** Subtracts m once if a >= m */
    private void reduce(int[] a) {
        int borrow = 0;
        for (int i = 0; i < LIMBS; i++) {
            borrow = ((a[i] - m[i] - borrow) >> BITS) & 1;
        }
        final int mask = borrow - 1; // all ones if a >= m
        int carry = 0;
        for (int i = 0; i < LIMBS; i++) {
            final int v = a[i] - (m[i] & mask) + carry;
            a[i] = v & MASK;
            carry = v >> BITS;
        }
    }

    /** o = a + b; the arrays may be the same */
    void add(int[] o, int[] a, int[] b) {
        int carry = 0;
        for (int i = 0; i < LIMBS; i++) {
            final int v = a[i] + b[i] + carry;
            o[i] = v & MASK;
            carry = v >> BITS;
        }
        reduce(o);
    }

    /** o = a - b */
    void sub(int[] o, int[] a, int[] b) {
        int carry = 0;
        for (int i = 0; i < LIMBS; i++) {
            final int v = a[i] - b[i] + m[i] + carry;
            o[i] = v & MASK;
            carry = v >> BITS;
        }
        reduce(o);
    }

    /** o = a * b / R */
    void mul(int[] o, int[] a, int[] b) {
        final int[] t = new int[LIMBS + 1];
        final int[] n = m;
        for (int i = 0; i < LIMBS; i++) {
            final int ai = a[i];
            final int low = t[0] + ai * b[0];
            final int q = ((low & MASK) * factor) & MASK;
            t[0] = t[1] + ai * b[1] + q * n[1] + ((low + q * n[0]) >> BITS);
            for (int j = 2; j < LIMBS; j++) {
                t[j - 1] = t[j] + ai * b[j] + q * n[j];
            }
            t[LIMBS - 1] = 0;
        }
        int carry = 0;
        for (int i = 0; i < LIMBS; i++) {
            final int v = t[i] + carry;
            o[i] = v & MASK;
            carry = v >> BITS;
        }
        reduce(o);
    }

    /** 1 / a, as a^(m - 2) */
    int[] invert(int[] a) {
        final byte[] e = Bytes.copy(bytes, 0, 32);
        e[31] = (byte) (e[31] - 2); // the last byte of both moduli is above 2
        final int[] r = copy(one);
        for (int i = 0; i < 256; i++) {
            mul(r, r, r);
            if (((e[i >> 3] >> (7 - (i & 7))) & 1) != 0) {
                mul(r, r, a);
            }
        }
        return r;
    }
}
