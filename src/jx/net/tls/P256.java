package jx.net.tls;

/**
 * Signatures with ECDSA on the curve P-256 and SHA-256 (FIPS 186-4), int arithmetic only: for the
 * certificate of a TLS server ("ecdsa_secp256r1_sha256") and for ACME ("ES256").
 *
 * The points are added with formulas that hold for all points (Renes, Costello, Batina 2015,
 * algorithm 4), and the multiplication reads its whole table at each step, so neither the steps
 * nor the memory accesses depend on the secret number. The nonce of a signature comes from the key
 * and the message (RFC 6979): it does not need a good random source.
 */
public final class P256 {

    private static final Modulus P = new Modulus(
        bytes("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"));
    private static final Modulus N = new Modulus(
        bytes("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"));
    private static final int[] B = P.enter(
        bytes("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b"));
    private static final int[][] G = {
        P.enter(bytes("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")),
        P.enter(bytes("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")),
        Modulus.copy(P.one)
    };

    private P256() {
    }

    private static byte[] bytes(String hex) {
        final byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) ((digit(hex.charAt(2 * i)) << 4) | digit(hex.charAt(2 * i + 1)));
        }
        return b;
    }

    private static int digit(char c) {
        return c <= '9' ? c - '0' : c - 'a' + 10;
    }

    // ---------------------------------------------------------------- points: {X, Y, Z}

    private static int[][] infinity() {
        final int[][] r = new int[3][];
        r[0] = new int[Modulus.LIMBS];
        r[1] = Modulus.copy(P.one);
        r[2] = new int[Modulus.LIMBS];
        return r;
    }

    /** a + b, for all points: also a = b, a = -b and the point at infinity */
    private static int[][] add(int[][] a, int[][] b) {
        final Modulus p = P;
        final int[] t0 = new int[Modulus.LIMBS];
        final int[] t1 = new int[Modulus.LIMBS];
        final int[] t2 = new int[Modulus.LIMBS];
        final int[] t3 = new int[Modulus.LIMBS];
        final int[] t4 = new int[Modulus.LIMBS];
        final int[] x = new int[Modulus.LIMBS];
        final int[] y = new int[Modulus.LIMBS];
        final int[] z = new int[Modulus.LIMBS];
        p.mul(t0, a[0], b[0]);
        p.mul(t1, a[1], b[1]);
        p.mul(t2, a[2], b[2]);
        p.add(t3, a[0], a[1]);
        p.add(t4, b[0], b[1]);
        p.mul(t3, t3, t4);
        p.add(t4, t0, t1);
        p.sub(t3, t3, t4);
        p.add(t4, a[1], a[2]);
        p.add(x, b[1], b[2]);
        p.mul(t4, t4, x);
        p.add(x, t1, t2);
        p.sub(t4, t4, x);
        p.add(x, a[0], a[2]);
        p.add(y, b[0], b[2]);
        p.mul(x, x, y);
        p.add(y, t0, t2);
        p.sub(y, x, y);
        p.mul(z, B, t2);
        p.sub(x, y, z);
        p.add(z, x, x);
        p.add(x, x, z);
        p.sub(z, t1, x);
        p.add(x, t1, x);
        p.mul(y, B, y);
        p.add(t1, t2, t2);
        p.add(t2, t1, t2);
        p.sub(y, y, t2);
        p.sub(y, y, t0);
        p.add(t1, y, y);
        p.add(y, t1, y);
        p.add(t1, t0, t0);
        p.add(t0, t1, t0);
        p.sub(t0, t0, t2);
        p.mul(t1, t4, y);
        p.mul(t2, t0, y);
        p.mul(y, x, z);
        p.add(y, y, t2);
        p.mul(x, t3, x);
        p.sub(x, x, t1);
        p.mul(z, t4, z);
        p.mul(t1, t3, t0);
        p.add(z, z, t1);
        final int[][] r = new int[3][];
        r[0] = x;
        r[1] = y;
        r[2] = z;
        return r;
    }

    /** k * point, with k as 32 big endian bytes */
    private static int[][] multiply(byte[] k, int[][] point) {
        final int[][][] table = new int[16][][];
        table[0] = infinity();
        for (int i = 1; i < 16; i++) {
            table[i] = add(table[i - 1], point);
        }
        int[][] r = infinity();
        for (int i = 0; i < 64; i++) {
            for (int d = 0; d < 4; d++) {
                r = add(r, r);
            }
            final int digit = (k[i >> 1] >> ((i & 1) == 0 ? 4 : 0)) & 15;
            r = add(r, select(table, digit));
            Thread.yield(); // threads are not preempted on this system
        }
        return r;
    }

    private static int[][] select(int[][][] table, int digit) {
        final int[][] r = new int[3][];
        for (int c = 0; c < 3; c++) {
            r[c] = new int[Modulus.LIMBS];
        }
        for (int i = 0; i < 16; i++) {
            final int mask = ((i ^ digit) - 1) >> 31; // all ones for i == digit
            for (int c = 0; c < 3; c++) {
                final int[] from = table[i][c];
                final int[] to = r[c];
                for (int j = 0; j < Modulus.LIMBS; j++) {
                    to[j] |= from[j] & mask;
                }
            }
        }
        return r;
    }

    // ---------------------------------------------------------------- keys

    /** A private key from random bytes, or null if they are not in the range (try again then) */
    public static byte[] privateKey(byte[] random) {
        return isPrivateKey(random) ? Bytes.copy(random, 0, 32) : null;
    }

    public static boolean isPrivateKey(byte[] key) {
        return key.length == 32 && N.inRange(key);
    }

    /** The public key: 65 bytes, 4 || x || y */
    public static byte[] publicKey(byte[] privateKey) {
        final int[][] q = multiply(privateKey, G);
        final int[] inverse = P.invert(q[2]);
        final int[] x = new int[Modulus.LIMBS];
        final int[] y = new int[Modulus.LIMBS];
        P.mul(x, q[0], inverse);
        P.mul(y, q[1], inverse);
        final Bytes b = new Bytes(65);
        b.add8(4).add(P.leave(x)).add(P.leave(y));
        return b.toArray();
    }

    // ---------------------------------------------------------------- ECDH

    /**
     * The secret that two sides share (ECDH), as Bluetooth uses it for pairing.
     *
     * @return the x coordinate, or null if the public key is not a point on the curve
     */
    public static byte[] sharedSecret(byte[] privateKey, byte[] publicKey) {
        if (!isPrivateKey(privateKey) || !isPublicKey(publicKey)) {
            return null;
        }
        final int[][] q = multiply(privateKey, pointOf(publicKey));
        final int[] x = new int[Modulus.LIMBS];
        P.mul(x, q[0], P.invert(q[2]));
        return P.leave(x);
    }

    // ---------------------------------------------------------------- ECDSA

    /** The signature of a SHA-256 hash: r || s, 32 bytes each, as JWS wants it */
    public static byte[] sign(byte[] privateKey, byte[] hash) {
        final int[] d = N.enter(privateKey);
        final int[] e = N.enter(hash);
        // RFC 6979, 3.2
        final byte[] seed = Bytes.concat(privateKey, N.leave(e));
        byte[] v = new byte[32];
        for (int i = 0; i < 32; i++) {
            v[i] = 1;
        }
        byte[] key = new byte[32];
        for (int i = 0; i < 2; i++) {
            final Bytes b = new Bytes(97);
            b.add(v).add8(i).add(seed);
            key = Hkdf.hmac(key, b.array(), 0, b.length());
            v = Hkdf.hmac(key, v);
        }
        while (true) {
            v = Hkdf.hmac(key, v);
            if (N.inRange(v)) {
                final byte[] signature = sign(d, e, v);
                if (signature != null) {
                    return signature;
                }
            }
            key = Hkdf.hmac(key, Bytes.concat(v, new byte[1]));
            v = Hkdf.hmac(key, v);
        }
    }

    private static byte[] sign(int[] d, int[] e, byte[] nonce) {
        final int[] r = xOf(multiply(nonce, G));
        final int[] s = new int[Modulus.LIMBS];
        N.mul(s, r, d);
        N.add(s, s, e);
        N.mul(s, s, N.invert(N.enter(nonce)));
        if (Modulus.isZero(r) || Modulus.isZero(s)) {
            return null;
        }
        return Bytes.concat(N.leave(r), N.leave(s));
    }

    /** The x coordinate of a point, modulo n */
    private static int[] xOf(int[][] point) {
        final int[] x = new int[Modulus.LIMBS];
        P.mul(x, point[0], P.invert(point[2]));
        return N.enter(P.leave(x));
    }

    /** Is r || s the signature of the hash with this public key? */
    public static boolean verify(byte[] publicKey, byte[] hash, byte[] signature) {
        if (!isPublicKey(publicKey) || signature.length != 64) {
            return false;
        }
        final byte[] r = Bytes.copy(signature, 0, 32);
        final byte[] s = Bytes.copy(signature, 32, 32);
        if (!N.inRange(r) || !N.inRange(s)) {
            return false;
        }
        final int[] w = N.invert(N.enter(s));
        final int[] u1 = new int[Modulus.LIMBS];
        final int[] u2 = new int[Modulus.LIMBS];
        N.mul(u1, N.enter(hash), w);
        N.mul(u2, N.enter(r), w);
        final int[][] q = add(multiply(N.leave(u1), G), multiply(N.leave(u2), pointOf(publicKey)));
        return !Modulus.isZero(q[2]) && Modulus.equal(xOf(q), N.enter(r));
    }

    private static int[][] pointOf(byte[] publicKey) {
        final int[][] q = new int[3][];
        q[0] = P.enter(Bytes.copy(publicKey, 1, 32));
        q[1] = P.enter(Bytes.copy(publicKey, 33, 32));
        q[2] = Modulus.copy(P.one);
        return q;
    }

    /** 65 bytes, and a point on the curve: y^2 = x^3 - 3x + b */
    public static boolean isPublicKey(byte[] key) {
        if (key.length != 65 || key[0] != 4) {
            return false;
        }
        final int[][] q = pointOf(key);
        final int[] left = new int[Modulus.LIMBS];
        final int[] right = new int[Modulus.LIMBS];
        P.mul(left, q[1], q[1]);
        P.mul(right, q[0], q[0]);
        for (int i = 0; i < 3; i++) {
            P.sub(right, right, P.one);
        }
        P.mul(right, right, q[0]);
        P.add(right, right, B);
        return Modulus.equal(left, right);
    }
}
