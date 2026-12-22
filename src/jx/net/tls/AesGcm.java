package jx.net.tls;

/**
 * AES-128 (FIPS 197) in Galois/Counter Mode (NIST SP 800-38D), as TLS_AES_128_GCM_SHA256 uses
 * it: 12 byte nonces, 16 byte tags. Int arithmetic only. Not resistant to timing attacks
 * (table lookups), which is fine for a browser on a single user machine.
 */
public final class AesGcm {

    public static final int TAG_LENGTH = 16;

    private static final byte[] SBOX = new byte[256];

    static {
        // The S-box from the multiplicative inverse in GF(2^8) and the affine map
        int p = 1;
        int q = 1;
        do {
            // p * 3
            p = (p ^ (p << 1) ^ ((p & 0x80) != 0 ? 0x1b : 0)) & 0xff;
            // q / 3
            q ^= q << 1;
            q ^= q << 2;
            q ^= q << 4;
            q &= 0xff;
            if ((q & 0x80) != 0) {
                q ^= 0x09;
            }
            final int x = q ^ rotl8(q, 1) ^ rotl8(q, 2) ^ rotl8(q, 3) ^ rotl8(q, 4);
            SBOX[p] = (byte) (x ^ 0x63);
        } while (p != 1);
        SBOX[0] = 0x63;
    }

    private static int rotl8(int x, int n) {
        return ((x << n) | (x >> (8 - n))) & 0xff;
    }

    /** 11 round keys of 16 bytes */
    private final int[] roundKeys = new int[176];
    /** The hash key H = E(K, 0), as four big endian ints */
    private final int[] hashKey = new int[4];
    private final int[] state = new int[16];
    private final byte[] block = new byte[16];

    public AesGcm(byte[] key) {
        expandKey(key);
        final byte[] h = new byte[16];
        encryptBlock(h, h);
        for (int i = 0; i < 4; i++) {
            hashKey[i] = Bytes.get32(h, i * 4);
        }
    }

    // ---------------------------------------------------------------- AES

    private void expandKey(byte[] key) {
        for (int i = 0; i < 16; i++) {
            roundKeys[i] = key[i] & 0xff;
        }
        int rcon = 1;
        for (int i = 16; i < 176; i += 4) {
            int t0 = roundKeys[i - 4];
            int t1 = roundKeys[i - 3];
            int t2 = roundKeys[i - 2];
            int t3 = roundKeys[i - 1];
            if (i % 16 == 0) {
                final int t = t0;
                t0 = (SBOX[t1] & 0xff) ^ rcon;
                t1 = SBOX[t2] & 0xff;
                t2 = SBOX[t3] & 0xff;
                t3 = SBOX[t] & 0xff;
                rcon = xtime(rcon);
            }
            roundKeys[i] = roundKeys[i - 16] ^ t0;
            roundKeys[i + 1] = roundKeys[i - 15] ^ t1;
            roundKeys[i + 2] = roundKeys[i - 14] ^ t2;
            roundKeys[i + 3] = roundKeys[i - 13] ^ t3;
        }
    }

    private static int xtime(int x) {
        return ((x << 1) ^ ((x & 0x80) != 0 ? 0x1b : 0)) & 0xff;
    }

    /** out = E(K, in), one block of plain AES; in and out may be the same array */
    public void encryptBlock(byte[] in, byte[] out) {
        final int[] s = state;
        for (int i = 0; i < 16; i++) {
            s[i] = (in[i] & 0xff) ^ roundKeys[i];
        }
        for (int round = 1; round <= 10; round++) {
            // SubBytes and ShiftRows: the byte of row r in column c comes from column c + r
            final int s0 = SBOX[s[0]] & 0xff, s1 = SBOX[s[5]] & 0xff, s2 = SBOX[s[10]] & 0xff, s3 = SBOX[s[15]] & 0xff;
            final int s4 = SBOX[s[4]] & 0xff, s5 = SBOX[s[9]] & 0xff, s6 = SBOX[s[14]] & 0xff, s7 = SBOX[s[3]] & 0xff;
            final int s8 = SBOX[s[8]] & 0xff, s9 = SBOX[s[13]] & 0xff, s10 = SBOX[s[2]] & 0xff, s11 = SBOX[s[7]] & 0xff;
            final int s12 = SBOX[s[12]] & 0xff, s13 = SBOX[s[1]] & 0xff, s14 = SBOX[s[6]] & 0xff, s15 = SBOX[s[11]] & 0xff;
            s[0] = s0; s[1] = s1; s[2] = s2; s[3] = s3;
            s[4] = s4; s[5] = s5; s[6] = s6; s[7] = s7;
            s[8] = s8; s[9] = s9; s[10] = s10; s[11] = s11;
            s[12] = s12; s[13] = s13; s[14] = s14; s[15] = s15;
            if (round != 10) {
                for (int c = 0; c < 16; c += 4) {
                    final int a0 = s[c], a1 = s[c + 1], a2 = s[c + 2], a3 = s[c + 3];
                    final int all = a0 ^ a1 ^ a2 ^ a3;
                    s[c] = a0 ^ all ^ xtime(a0 ^ a1);
                    s[c + 1] = a1 ^ all ^ xtime(a1 ^ a2);
                    s[c + 2] = a2 ^ all ^ xtime(a2 ^ a3);
                    s[c + 3] = a3 ^ all ^ xtime(a3 ^ a0);
                }
            }
            final int k = round * 16;
            for (int i = 0; i < 16; i++) {
                s[i] ^= roundKeys[k + i];
            }
        }
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) s[i];
        }
    }

    // ---------------------------------------------------------------- GCM

    /** Encrypts data in place with the counter blocks after J0 = nonce || 1 */
    private void counterMode(byte[] nonce, byte[] data, int offset, int length) {
        final byte[] counter = new byte[16];
        System.arraycopy(nonce, 0, counter, 0, 12);
        int n = 2;
        for (int done = 0; done < length; done += 16) {
            Bytes.put32(counter, 12, n++);
            encryptBlock(counter, block);
            final int m = Math.min(16, length - done);
            for (int i = 0; i < m; i++) {
                data[offset + done + i] ^= block[i];
            }
        }
    }

    /** The tag of the additional data and the ciphertext */
    private byte[] tag(byte[] nonce, byte[] aad, int aadOffset, int aadLength,
                       byte[] data, int offset, int length) {
        final int[] y = new int[4];
        ghash(y, aad, aadOffset, aadLength);
        ghash(y, data, offset, length);
        // The lengths in bits, 64 bits each
        final byte[] lengths = new byte[16];
        Bytes.put32(lengths, 4, aadLength << 3);
        Bytes.put32(lengths, 0, aadLength >>> 29);
        Bytes.put32(lengths, 12, length << 3);
        Bytes.put32(lengths, 8, length >>> 29);
        ghash(y, lengths, 0, 16);
        final byte[] j0 = new byte[16];
        System.arraycopy(nonce, 0, j0, 0, 12);
        j0[15] = 1;
        encryptBlock(j0, j0);
        final byte[] t = new byte[16];
        for (int i = 0; i < 4; i++) {
            Bytes.put32(t, i * 4, y[i] ^ Bytes.get32(j0, i * 4));
        }
        return t;
    }

    /** y = (y ^ block) * H for each 16 byte block, the last one padded with zeros */
    private void ghash(int[] y, byte[] data, int offset, int length) {
        final byte[] b = block;
        for (int done = 0; done < length; done += 16) {
            final int m = Math.min(16, length - done);
            for (int i = 0; i < 16; i++) {
                b[i] = i < m ? data[offset + done + i] : 0;
            }
            int x0 = y[0] ^ Bytes.get32(b, 0);
            int x1 = y[1] ^ Bytes.get32(b, 4);
            int x2 = y[2] ^ Bytes.get32(b, 8);
            int x3 = y[3] ^ Bytes.get32(b, 12);
            // z = x * H in GF(2^128), bit by bit, the bits as GCM orders them
            int z0 = 0, z1 = 0, z2 = 0, z3 = 0;
            int v0 = hashKey[0], v1 = hashKey[1], v2 = hashKey[2], v3 = hashKey[3];
            for (int i = 0; i < 128; i++) {
                final int word = i < 32 ? x0 : i < 64 ? x1 : i < 96 ? x2 : x3;
                if (((word >>> (31 - (i & 31))) & 1) != 0) {
                    z0 ^= v0;
                    z1 ^= v1;
                    z2 ^= v2;
                    z3 ^= v3;
                }
                final int lsb = v3 & 1;
                v3 = (v3 >>> 1) | (v2 << 31);
                v2 = (v2 >>> 1) | (v1 << 31);
                v1 = (v1 >>> 1) | (v0 << 31);
                v0 = v0 >>> 1;
                if (lsb != 0) {
                    v0 ^= 0xe1000000;
                }
            }
            y[0] = z0;
            y[1] = z1;
            y[2] = z2;
            y[3] = z3;
        }
    }

    /** Encrypts plaintext; returns ciphertext and tag */
    public byte[] seal(byte[] nonce, byte[] aad, byte[] plaintext, int offset, int length) {
        final byte[] out = new byte[length + TAG_LENGTH];
        System.arraycopy(plaintext, offset, out, 0, length);
        counterMode(nonce, out, 0, length);
        final byte[] t = tag(nonce, aad, 0, aad.length, out, 0, length);
        System.arraycopy(t, 0, out, length, TAG_LENGTH);
        return out;
    }

    /**
     * Decrypts ciphertext with its tag at the end.
     * @return the plaintext, or null if the tag is wrong
     */
    public byte[] open(byte[] nonce, byte[] aad, byte[] data, int offset, int length) {
        if (length < TAG_LENGTH) {
            return null;
        }
        final int n = length - TAG_LENGTH;
        final byte[] t = tag(nonce, aad, 0, aad.length, data, offset, n);
        if (!Bytes.equal(t, 0, data, offset + n, TAG_LENGTH)) {
            return null;
        }
        final byte[] out = Bytes.copy(data, offset, n);
        counterMode(nonce, out, 0, n);
        return out;
    }
}
