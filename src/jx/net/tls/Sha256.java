package jx.net.tls;

/**
 * SHA-256 (FIPS 180-4) with int arithmetic only: the system compiler has no long
 * operations. The message length is counted in two ints.
 */
public final class Sha256 {

    public static final int LENGTH = 32;
    public static final int BLOCK = 64;

    private static final int[] K = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    };

    private final int[] h = new int[8];
    private final int[] w = new int[64];
    private final byte[] buffer = new byte[BLOCK];
    private int buffered;
    /** Bytes so far: low and high 32 bits */
    private int countLow;
    private int countHigh;

    public Sha256() {
        reset();
    }

    public void reset() {
        h[0] = 0x6a09e667;
        h[1] = 0xbb67ae85;
        h[2] = 0x3c6ef372;
        h[3] = 0xa54ff53a;
        h[4] = 0x510e527f;
        h[5] = 0x9b05688c;
        h[6] = 0x1f83d9ab;
        h[7] = 0x5be0cd19;
        buffered = 0;
        countLow = 0;
        countHigh = 0;
    }

    public void update(byte[] data) {
        update(data, 0, data.length);
    }

    public void update(byte[] data, int offset, int length) {
        final int before = countLow;
        countLow += length;
        // Unsigned overflow of the low part
        if ((before ^ 0x80000000) > (countLow ^ 0x80000000)) {
            countHigh++;
        }
        while (length > 0) {
            int n = BLOCK - buffered;
            if (n > length) {
                n = length;
            }
            System.arraycopy(data, offset, buffer, buffered, n);
            buffered += n;
            offset += n;
            length -= n;
            if (buffered == BLOCK) {
                compress();
                buffered = 0;
            }
        }
    }

    /** The hash of everything so far; then starts again */
    public byte[] digest() {
        // The length in bits, 64 bits big endian
        final int bitsHigh = (countHigh << 3) | (countLow >>> 29);
        final int bitsLow = countLow << 3;
        buffer[buffered++] = (byte) 0x80;
        if (buffered > BLOCK - 8) {
            while (buffered < BLOCK) {
                buffer[buffered++] = 0;
            }
            compress();
            buffered = 0;
        }
        while (buffered < BLOCK - 8) {
            buffer[buffered++] = 0;
        }
        Bytes.put32(buffer, 56, bitsHigh);
        Bytes.put32(buffer, 60, bitsLow);
        compress();
        final byte[] out = new byte[LENGTH];
        for (int i = 0; i < 8; i++) {
            Bytes.put32(out, i * 4, h[i]);
        }
        reset();
        return out;
    }

    public static byte[] hash(byte[] data) {
        return hash(data, 0, data.length);
    }

    public static byte[] hash(byte[] data, int offset, int length) {
        final Sha256 sha = new Sha256();
        sha.update(data, offset, length);
        return sha.digest();
    }

    private void compress() {
        for (int i = 0; i < 16; i++) {
            w[i] = Bytes.get32(buffer, i * 4);
        }
        for (int i = 16; i < 64; i++) {
            final int x = w[i - 15];
            final int y = w[i - 2];
            final int s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
            final int s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        int a = h[0];
        int b = h[1];
        int c = h[2];
        int d = h[3];
        int e = h[4];
        int f = h[5];
        int g = h[6];
        int hh = h[7];
        for (int i = 0; i < 64; i++) {
            final int s1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
            final int ch = (e & f) ^ (~e & g);
            final int t1 = hh + s1 + ch + K[i] + w[i];
            final int s0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
            final int maj = (a & b) ^ (a & c) ^ (b & c);
            final int t2 = s0 + maj;
            hh = g;
            g = f;
            f = e;
            e = d + t1;
            d = c;
            c = b;
            b = a;
            a = t1 + t2;
        }
        h[0] += a;
        h[1] += b;
        h[2] += c;
        h[3] += d;
        h[4] += e;
        h[5] += f;
        h[6] += g;
        h[7] += hh;
    }
}
