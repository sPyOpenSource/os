package jx.net.tls;

/** HMAC-SHA256 (RFC 2104) and HKDF (RFC 5869) with the labels of TLS 1.3 (RFC 8446, 7.1) */
public final class Hkdf {

    private Hkdf() {
    }

    public static byte[] hmac(byte[] key, byte[] data) {
        return hmac(key, data, 0, data.length);
    }

    public static byte[] hmac(byte[] key, byte[] data, int offset, int length) {
        if (key.length > Sha256.BLOCK) {
            key = Sha256.hash(key);
        }
        final byte[] pad = new byte[Sha256.BLOCK];
        for (int i = 0; i < Sha256.BLOCK; i++) {
            pad[i] = (byte) ((i < key.length ? key[i] : 0) ^ 0x36);
        }
        final Sha256 sha = new Sha256();
        sha.update(pad);
        sha.update(data, offset, length);
        final byte[] inner = sha.digest();
        for (int i = 0; i < Sha256.BLOCK; i++) {
            pad[i] = (byte) ((i < key.length ? key[i] : 0) ^ 0x5c);
        }
        sha.update(pad);
        sha.update(inner);
        return sha.digest();
    }

    public static byte[] extract(byte[] salt, byte[] ikm) {
        return hmac(salt.length == 0 ? new byte[Sha256.LENGTH] : salt, ikm);
    }

    public static byte[] expand(byte[] prk, byte[] info, int length) {
        final byte[] out = new byte[length];
        byte[] t = new byte[0];
        int done = 0;
        for (int i = 1; done < length; i++) {
            final Bytes input = new Bytes(t.length + info.length + 1);
            input.add(t).add(info).add8(i);
            t = hmac(prk, input.array(), 0, input.length());
            final int n = Math.min(t.length, length - done);
            System.arraycopy(t, 0, out, done, n);
            done += n;
        }
        return out;
    }

    /** HKDF-Expand-Label(secret, label, context, length) */
    public static byte[] expandLabel(byte[] secret, String label, byte[] context, int length) {
        final Bytes info = new Bytes(64 + context.length);
        info.add16(length);
        info.add8(6 + label.length()).addAscii("tls13 ").addAscii(label);
        info.add8(context.length).add(context);
        return expand(secret, info.toArray(), length);
    }

    /** Derive-Secret(secret, label, messages), with the hash of the messages */
    public static byte[] deriveSecret(byte[] secret, String label, byte[] transcriptHash) {
        return expandLabel(secret, label, transcriptHash, Sha256.LENGTH);
    }
}
