package jx.net.tls;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * What both ends of a TLS 1.3 connection (RFC 8446) with TLS_AES_128_GCM_SHA256 have in common:
 * the records, the transcript of the handshake and the application data.
 */
public abstract class TlsConnection {

    static final int CONTENT_CHANGE_CIPHER_SPEC = 20;
    static final int CONTENT_ALERT = 21;
    static final int CONTENT_HANDSHAKE = 22;
    static final int CONTENT_APPLICATION_DATA = 23;

    static final int HS_CLIENT_HELLO = 1;
    static final int HS_SERVER_HELLO = 2;
    static final int HS_NEW_SESSION_TICKET = 4;
    static final int HS_ENCRYPTED_EXTENSIONS = 8;
    static final int HS_CERTIFICATE = 11;
    static final int HS_CERTIFICATE_REQUEST = 13;
    static final int HS_CERTIFICATE_VERIFY = 15;
    static final int HS_FINISHED = 20;
    static final int HS_KEY_UPDATE = 24;

    static final int TLS_AES_128_GCM_SHA256 = 0x1301;
    static final int GROUP_X25519 = 0x001d;
    private static final int MAX_RECORD = 16384 + 256;
    private static final int MAX_HANDSHAKE = 65536;

    private final InputStream in;
    private final OutputStream out;
    private final byte[] seed;

    /** All handshake messages so far, for the transcript hash */
    final Bytes transcript = new Bytes(4096);
    /** Handshake messages received but not yet handled */
    private final Bytes handshakeBuffer = new Bytes(4096);
    /** Application data received but not yet read */
    private byte[] appData = new byte[0];
    private int appPosition;

    private AesGcm readCipher;
    private byte[] readIv;
    private int readSequence;
    /** For KeyUpdate */
    private byte[] readSecret;
    private AesGcm writeCipher;
    private byte[] writeIv;
    private int writeSequence;
    private byte[] writeSecret;

    private boolean closed;

    /** @param seed at least 32 bytes that nobody can guess, for the keys of this connection */
    TlsConnection(InputStream in, OutputStream out, byte[] seed) {
        this.in = in;
        this.out = out;
        this.seed = seed;
    }

    /** Before the first read or write
     * @throws java.io.IOException */
    public abstract void handshake() throws IOException;

    final byte[] transcriptHash() {
        return Sha256.hash(transcript.array(), 0, transcript.length());
    }

    /** 32 bytes from the seed: SHA-256(seed, label) */
    final byte[] randomBytes(String label) {
        final Bytes b = new Bytes(seed.length + label.length());
        b.add(seed).addAscii(label);
        return Sha256.hash(b.array(), 0, b.length());
    }

    final void setReadKeys(byte[] secret) {
        readCipher = new AesGcm(Hkdf.expandLabel(secret, "key", new byte[0], 16));
        readIv = Hkdf.expandLabel(secret, "iv", new byte[0], 12);
        readSequence = 0;
        readSecret = secret;
    }

    final void setWriteKeys(byte[] secret) {
        writeCipher = new AesGcm(Hkdf.expandLabel(secret, "key", new byte[0], 16));
        writeIv = Hkdf.expandLabel(secret, "iv", new byte[0], 12);
        writeSequence = 0;
        writeSecret = secret;
    }

    /** The per-record nonce: the IV with the sequence number in its last bytes */
    private static byte[] nonce(byte[] iv, int sequence) {
        final byte[] n = Bytes.copy(iv, 0, 12);
        n[8] ^= (byte) (sequence >> 24);
        n[9] ^= (byte) (sequence >> 16);
        n[10] ^= (byte) (sequence >> 8);
        n[11] ^= (byte) sequence;
        return n;
    }

    // ---------------------------------------------------------------- records

    final void writeRecord(int type, byte[] data, int offset, int length, int version) throws IOException {
        final byte[] record = new byte[5 + length];
        record[0] = (byte) type;
        record[1] = (byte) (version >> 8);
        record[2] = (byte) version;
        record[3] = (byte) (length >> 8);
        record[4] = (byte) length;
        System.arraycopy(data, offset, record, 5, length);
        out.write(record);
        out.flush();
    }

    final void writeEncrypted(int type, byte[] data, int offset, int length) throws IOException {
        final byte[] inner = new byte[length + 1];
        System.arraycopy(data, offset, inner, 0, length);
        inner[length] = (byte) type;
        final int sealedLength = inner.length + AesGcm.TAG_LENGTH;
        final byte[] header = {CONTENT_APPLICATION_DATA, 3, 3, (byte) (sealedLength >> 8), (byte) sealedLength};
        final byte[] sealed = writeCipher.seal(nonce(writeIv, writeSequence++), header, inner, 0, inner.length);
        final byte[] record = Bytes.concat(header, sealed);
        out.write(record);
        out.flush();
    }

    private void readFully(byte[] b, int length) throws IOException {
        for (int i = 0; i < length; i++) {
            final int c = in.read();
            if (c < 0) {
                throw new IOException("TLS: the peer closed the connection");
            }
            b[i] = (byte) c;
        }
    }

    /**
     * Reads one record and puts its content where it belongs.
     * @return the content type, after decryption
     */
    private int readRecord() throws IOException {
        final byte[] header = new byte[5];
        readFully(header, 5);
        final int type = header[0] & 0xff;
        final int length = Bytes.get16(header, 3);
        if (length > MAX_RECORD) {
            throw new IOException("TLS: a record of " + length + " bytes is too long");
        }
        final byte[] body = new byte[length];
        readFully(body, length);

        if (type == CONTENT_CHANGE_CIPHER_SPEC) {
            return type; // compatibility record, ignored
        }
        if (type == CONTENT_ALERT && readCipher == null) {
            throw new IOException("TLS: the peer sent alert " + (length >= 2 ? body[1] & 0xff : 0));
        }
        if (readCipher == null) {
            if (type != CONTENT_HANDSHAKE) {
                throw new IOException("TLS: unexpected record type " + type);
            }
            handshakeBuffer.add(body);
            return type;
        }
        if (type != CONTENT_APPLICATION_DATA) {
            throw new IOException("TLS: unexpected record type " + type);
        }
        final byte[] plain = readCipher.open(nonce(readIv, readSequence++), header, body, 0, length);
        if (plain == null) {
            throw new IOException("TLS: a record does not decrypt (bad tag)");
        }
        // The real content type is the last byte that is not zero
        int end = plain.length - 1;
        while (end >= 0 && plain[end] == 0) {
            end--;
        }
        if (end < 0) {
            throw new IOException("TLS: an empty record");
        }
        final int inner = plain[end] & 0xff;
        switch (inner) {
            case CONTENT_HANDSHAKE:
                handshakeBuffer.add(plain, 0, end);
                break;
            case CONTENT_APPLICATION_DATA:
                final byte[] more = new byte[appData.length - appPosition + end];
                System.arraycopy(appData, appPosition, more, 0, appData.length - appPosition);
                System.arraycopy(plain, 0, more, appData.length - appPosition, end);
                appData = more;
                appPosition = 0;
                break;
            case CONTENT_ALERT:
                final int description = end >= 2 ? plain[1] & 0xff : 0;
                if (description == 0) {
                    closed = true; // close_notify
                } else {
                    throw new IOException("TLS: the peer sent alert " + description);
                }   break;
            default:
                throw new IOException("TLS: unexpected content type " + inner);
        }
        return inner;
    }

    /** The next whole handshake message, header included */
    final byte[] nextHandshake() throws IOException {
        while (true) {
            if (handshakeBuffer.length() >= 4) {
                final int length = Bytes.get24(handshakeBuffer.array(), 1);
                if (length > MAX_HANDSHAKE) {
                    throw new IOException("TLS: a handshake message of " + length + " bytes is too long");
                }
                if (handshakeBuffer.length() >= 4 + length) {
                    final byte[] message = Bytes.copy(handshakeBuffer.array(), 0, 4 + length);
                    handshakeBuffer.consume(4 + length);
                    return message;
                }
            }
            readRecord();
            if (closed) {
                throw new IOException("TLS: the peer closed the connection in the handshake");
            }
        }
    }

    // ---------------------------------------------------------------- application data

    /** Sends application data, in records of at most 16 KB
     * @param data
     * @throws java.io.IOException */
    public void write(byte[] data) throws IOException {
        for (int done = 0; done < data.length; done += 16384) {
            writeEncrypted(CONTENT_APPLICATION_DATA, data, done, Math.min(16384, data.length - done));
        }
    }

    /** The application data of the connection as streams
     * @return  */
    public final InputStream getInputStream() {
        return new Input(this);
    }

    /** Collects small writes; flush sends them, close also says goodbye
     * @return  */
    public final OutputStream getOutputStream() {
        return new Output(this);
    }

    private static final class Input extends InputStream {
        private final TlsConnection tls;

        Input(TlsConnection tls) {
            this.tls = tls;
        }

        @Override
        public int read() throws IOException {
            return tls.read();
        }
    }

    private static final class Output extends OutputStream {
        private final TlsConnection tls;
        private final byte[] buffer = new byte[4096];
        private int length;

        Output(TlsConnection tls) {
            this.tls = tls;
        }

        @Override
        public void write(int b) throws IOException {
            buffer[length++] = (byte) b;
            if (length == buffer.length) {
                flush();
            }
        }

        @Override
        public void flush() throws IOException {
            if (length > 0) {
                tls.writeEncrypted(CONTENT_APPLICATION_DATA, buffer, 0, length);
                length = 0;
            }
        }

        @Override
        public void close() throws IOException {
            flush();
            tls.close();
        }
    }

    /** The next byte of application data, or -1 when the server has closed the connection
     * @return
     * @throws java.io.IOException  */
    public int read() throws IOException {
        while (appPosition >= appData.length) {
            if (closed) {
                return -1;
            }
            readRecord();
            // NewSessionTicket and KeyUpdate after the handshake
            while (handshakeBuffer.length() >= 4
                    && handshakeBuffer.length() >= 4 + Bytes.get24(handshakeBuffer.array(), 1)) {
                final int type = handshakeBuffer.array()[0] & 0xff;
                if (type == HS_KEY_UPDATE) {
                    updateKeys(nextHandshake());
                    continue;
                }
                if (type != HS_NEW_SESSION_TICKET) {
                    throw new IOException("TLS: unexpected handshake message " + type);
                }
                handshakeBuffer.consume(4 + Bytes.get24(handshakeBuffer.array(), 1));
            }
        }
        return appData[appPosition++] & 0xff;
    }

    /** RFC 8446, 4.6.3 */
    private void updateKeys(byte[] message) throws IOException {
        if (message.length != 5) {
            throw new IOException("TLS: a bad KeyUpdate message");
        }
        setReadKeys(Hkdf.expandLabel(readSecret, "traffic upd", new byte[0], 32));
        if (message[4] == 1) {
            final byte[] answer = {HS_KEY_UPDATE, 0, 0, 1, 0};
            writeEncrypted(CONTENT_HANDSHAKE, answer, 0, answer.length);
            setWriteKeys(Hkdf.expandLabel(writeSecret, "traffic upd", new byte[0], 32));
        }
    }

    /** Tells the peer why the handshake fails (RFC 8446, 6) */
    final void sendAlert(int description) throws IOException {
        final byte[] alert = {2, (byte) description};
        if (writeCipher == null) {
            writeRecord(CONTENT_ALERT, alert, 0, 2, 0x0303);
        } else {
            writeEncrypted(CONTENT_ALERT, alert, 0, 2);
        }
    }

    /** Says goodbye (close_notify); the socket is the caller's
     * @throws java.io.IOException */
    public void close() throws IOException {
        final byte[] alert = {1, 0};
        writeEncrypted(CONTENT_ALERT, alert, 0, 2);
    }
}
