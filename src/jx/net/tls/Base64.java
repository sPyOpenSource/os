package jx.net.tls;

/** Base64 (RFC 4648), as in PEM files and, with the other alphabet and without padding, in JWS */
public final class Base64 {

    private static final String STANDARD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    private static final String URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    private Base64() {
    }

    public static String encode(byte[] data) {
        return encode(data, STANDARD, true);
    }

    /** base64url without padding */
    public static String encodeUrl(byte[] data) {
        return encode(data, URL, false);
    }

    private static String encode(byte[] data, String alphabet, boolean padding) {
        final StringBuffer s = new StringBuffer();
        for (int i = 0; i < data.length; i += 3) {
            final int left = data.length - i;
            final int v = ((data[i] & 0xff) << 16)
                | (left > 1 ? (data[i + 1] & 0xff) << 8 : 0)
                | (left > 2 ? data[i + 2] & 0xff : 0);
            s.append(alphabet.charAt((v >> 18) & 63));
            s.append(alphabet.charAt((v >> 12) & 63));
            if (left > 1) {
                s.append(alphabet.charAt((v >> 6) & 63));
            } else if (padding) {
                s.append('=');
            }
            if (left > 2) {
                s.append(alphabet.charAt(v & 63));
            } else if (padding) {
                s.append('=');
            }
        }
        return s.toString();
    }

    /** Standard Base64; other characters, such as line ends, are skipped */
    public static byte[] decode(String text) {
        final Bytes out = new Bytes(text.length() + 4);
        int bits = 0;
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            final int v = value(text.charAt(i));
            if (v < 0) {
                continue;
            }
            bits = ((bits << 6) | v) & 0xffffff;
            count++;
            if (count == 4) {
                out.add24(bits);
                count = 0;
            }
        }
        if (count == 3) {
            out.add16(bits >> 2);
        } else if (count == 2) {
            out.add8(bits >> 4);
        }
        return out.toArray();
    }

    private static int value(char c) {
        if (c >= 'A' && c <= 'Z') {
            return c - 'A';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 26;
        }
        if (c >= '0' && c <= '9') {
            return c - '0' + 52;
        }
        return c == '+' ? 62 : c == '/' ? 63 : -1;
    }
}
