package jx.net.tls;

/**
 * DER, the encoding of certificates and keys: static methods that write values, and an object that
 * reads the values of one constructed value in turn.
 */
public final class Der {

    public static final int BOOLEAN = 0x01;
    public static final int INTEGER = 0x02;
    public static final int BIT_STRING = 0x03;
    public static final int OCTET_STRING = 0x04;
    public static final int OID = 0x06;
    public static final int UTF8_STRING = 0x0c;
    public static final int UTC_TIME = 0x17;
    public static final int GENERALIZED_TIME = 0x18;
    public static final int SEQUENCE = 0x30;
    public static final int SET = 0x31;

    // ---------------------------------------------------------------- writing

    public static byte[] value(int tag, byte[] content) {
        final int n = content.length;
        final Bytes b = new Bytes(n + 6);
        b.add8(tag);
        if (n < 0x80) {
            b.add8(n);
        } else if (n < 0x100) {
            b.add8(0x81).add8(n);
        } else if (n < 0x10000) {
            b.add8(0x82).add16(n);
        } else {
            b.add8(0x83).add24(n);
        }
        return b.add(content).toArray();
    }

    public static byte[] concat(byte[][] parts) {
        final Bytes b = new Bytes(512);
        for (int i = 0; i < parts.length; i++) {
            b.add(parts[i]);
        }
        return b.toArray();
    }

    public static byte[] sequence(byte[][] parts) {
        return value(SEQUENCE, concat(parts));
    }

    /** A number that is not negative, big endian */
    public static byte[] integer(byte[] number) {
        int start = 0;
        while (start < number.length - 1 && number[start] == 0) {
            start++;
        }
        final Bytes b = new Bytes(number.length + 1);
        if (number[start] < 0) {
            b.add8(0);
        }
        b.add(number, start, number.length - start);
        return value(INTEGER, b.toArray());
    }

    public static byte[] bitString(byte[] content) {
        return value(BIT_STRING, Bytes.concat(new byte[1], content));
    }

    // ---------------------------------------------------------------- reading

    private final byte[] data;
    private int position;
    private final int end;
    /** The value that next() has read */
    private int start;
    private int contentStart;
    private int contentEnd;

    public Der(byte[] data) {
        this(data, 0, data.length);
    }

    private Der(byte[] data, int from, int to) {
        this.data = data;
        this.position = from;
        this.end = to;
    }

    public boolean hasNext() {
        return position < end;
    }

    /** The tag of the next value, or -1 */
    public int peek() {
        return position < end ? data[position] & 0xff : -1;
    }

    /** Goes to the next value and returns its tag */
    public int next() {
        start = position;
        if (end - position < 2) {
            throw new IllegalArgumentException("DER: unexpected end");
        }
        final int tag = data[position] & 0xff;
        int length = data[position + 1] & 0xff;
        int p = position + 2;
        if (length >= 0x80) {
            final int n = length & 0x7f;
            if (n < 1 || n > 3 || end - p < n) {
                throw new IllegalArgumentException("DER: bad length");
            }
            length = 0;
            for (int i = 0; i < n; i++) {
                length = (length << 8) | (data[p + i] & 0xff);
            }
            p += n;
        }
        if (length > end - p) {
            throw new IllegalArgumentException("DER: a value is too long");
        }
        contentStart = p;
        contentEnd = p + length;
        position = contentEnd;
        return tag;
    }

    /** next(), which must have this tag */
    public Der expect(int tag) {
        final int found = next();
        if (found != tag) {
            throw new IllegalArgumentException("DER: tag " + found + " instead of " + tag);
        }
        return this;
    }

    /** The values inside of the current value */
    public Der inside() {
        return new Der(data, contentStart, contentEnd);
    }

    public byte[] content() {
        return Bytes.copy(data, contentStart, contentEnd - contentStart);
    }

    /** The current value with its tag and length */
    public byte[] encoded() {
        return Bytes.copy(data, start, contentEnd - start);
    }
}
