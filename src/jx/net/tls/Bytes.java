package jx.net.tls;

/** Big endian numbers in byte arrays, and a growing byte buffer */
public final class Bytes {

    private byte[] data;
    private int length;

    public Bytes() {
        this(256);
    }

    public Bytes(int capacity) {
        data = new byte[capacity];
    }

    public int length() {
        return length;
    }

    public byte[] array() {
        return data;
    }

    public byte[] toArray() {
        final byte[] copy = new byte[length];
        System.arraycopy(data, 0, copy, 0, length);
        return copy;
    }

    public void clear() {
        length = 0;
    }

    /** Removes the first n bytes */
    public void consume(int n) {
        System.arraycopy(data, n, data, 0, length - n);
        length -= n;
    }

    private void room(int n) {
        if (length + n > data.length) {
            int size = data.length * 2;
            while (size < length + n) {
                size *= 2;
            }
            final byte[] more = new byte[size];
            System.arraycopy(data, 0, more, 0, length);
            data = more;
        }
    }

    public Bytes add8(int v) {
        room(1);
        data[length++] = (byte) v;
        return this;
    }

    public Bytes add16(int v) {
        room(2);
        data[length++] = (byte) (v >> 8);
        data[length++] = (byte) v;
        return this;
    }

    public Bytes add24(int v) {
        room(3);
        data[length++] = (byte) (v >> 16);
        data[length++] = (byte) (v >> 8);
        data[length++] = (byte) v;
        return this;
    }

    public Bytes add(byte[] b) {
        return add(b, 0, b.length);
    }

    public Bytes add(byte[] b, int offset, int n) {
        room(n);
        System.arraycopy(b, offset, data, length, n);
        length += n;
        return this;
    }

    /** ASCII text */
    public Bytes addAscii(String s) {
        room(s.length());
        for (int i = 0; i < s.length(); i++) {
            data[length++] = (byte) s.charAt(i);
        }
        return this;
    }

    /** Writes a 16 bit length at position at: the bytes added since then */
    public void put16Length(int at) {
        final int n = length - at - 2;
        data[at] = (byte) (n >> 8);
        data[at + 1] = (byte) n;
    }

    public void put24Length(int at) {
        final int n = length - at - 3;
        data[at] = (byte) (n >> 16);
        data[at + 1] = (byte) (n >> 8);
        data[at + 2] = (byte) n;
    }

    // ---------------------------------------------------------------- static helpers

    public static int get16(byte[] b, int at) {
        return ((b[at] & 0xff) << 8) | (b[at + 1] & 0xff);
    }

    public static int get24(byte[] b, int at) {
        return ((b[at] & 0xff) << 16) | ((b[at + 1] & 0xff) << 8) | (b[at + 2] & 0xff);
    }

    public static int get32(byte[] b, int at) {
        return ((b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16) | ((b[at + 2] & 0xff) << 8)
            | (b[at + 3] & 0xff);
    }

    public static void put32(byte[] b, int at, int v) {
        b[at] = (byte) (v >> 24);
        b[at + 1] = (byte) (v >> 16);
        b[at + 2] = (byte) (v >> 8);
        b[at + 3] = (byte) v;
    }

    public static byte[] concat(byte[] a, byte[] b) {
        final byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    public static byte[] copy(byte[] b, int offset, int n) {
        final byte[] r = new byte[n];
        System.arraycopy(b, offset, r, 0, n);
        return r;
    }

    /** Compares without leaving early, so the time tells nothing */
    public static boolean equal(byte[] a, int aOffset, byte[] b, int bOffset, int n) {
        int diff = 0;
        for (int i = 0; i < n; i++) {
            diff |= a[aOffset + i] ^ b[bOffset + i];
        }
        return diff == 0;
    }

    public static String hex(byte[] b) {
        final StringBuffer s = new StringBuffer();
        for (int i = 0; i < b.length; i++) {
            s.append("0123456789abcdef".charAt((b[i] >> 4) & 15));
            s.append("0123456789abcdef".charAt(b[i] & 15));
        }
        return s.toString();
    }
}
