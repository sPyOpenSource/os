package jx.net.tls;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * The server's end of a TLS 1.3 connection (RFC 8446): TLS_AES_128_GCM_SHA256, X25519, and a
 * certificate with a P-256 key. Every present browser can do that. TLS 1.2 is not supported.
 */
public final class TlsServer extends TlsConnection {

    private static final int ECDSA_P256_SHA256 = 0x0403;

    private static final int ALERT_HANDSHAKE_FAILURE = 40;
    private static final int ALERT_ILLEGAL_PARAMETER = 47;
    private static final int ALERT_DECODE_ERROR = 50;
    private static final int ALERT_DECRYPT_ERROR = 51;
    private static final int ALERT_PROTOCOL_VERSION = 70;

    private static final int EXT_SERVER_NAME = 0;
    private static final int EXT_GROUPS = 10;
    private static final int EXT_SIGNATURES = 13;
    private static final int EXT_ALPN = 16;
    private static final int EXT_VERSIONS = 43;
    private static final int EXT_KEY_SHARE = 51;

    private final TlsIdentity identity;

    // From the ClientHello
    private byte[] sessionId;
    private byte[] clientKey;
    private boolean offersX25519;
    private boolean offersHttp11;
    private String serverName;

    public TlsServer(InputStream in, OutputStream out, TlsIdentity identity, byte[] seed) {
        super(in, out, seed);
        this.identity = identity;
    }

    /** The host name the client asked for, or null
     * @return  */
    public String serverName() {
        return serverName;
    }

    @Override
    public void handshake() throws IOException {
        byte[] hello = nextHandshake();
        parseClientHello(hello);
        if (clientKey == null) {
            if (!offersX25519) {
                throw failure(ALERT_HANDSHAKE_FAILURE, "the client does not know X25519");
            }
            // It knows X25519 but has sent keys for other groups only: HelloRetryRequest.
            // The first ClientHello is replaced by its hash in the transcript (4.4.1).
            final Bytes first = new Bytes(36);
            first.add8(254).add24(Sha256.LENGTH).add(Sha256.hash(hello));
            transcript.add(first.toArray());
            final byte[] retry = serverHello(helloRetryRandom(), null);
            transcript.add(retry);
            writeRecord(CONTENT_HANDSHAKE, retry, 0, retry.length, 0x0303);
            sendChangeCipherSpec();
            hello = nextHandshake();
            parseClientHello(hello);
            if (clientKey == null) {
                throw failure(ALERT_ILLEGAL_PARAMETER, "the client sent no X25519 key again");
            }
        }
        final boolean retried = transcript.length() > 0;
        transcript.add(hello);

        final byte[] privateKey = randomBytes("x25519 key");
        final byte[] shared = X25519.sharedSecret(privateKey, clientKey);
        if (shared == null) {
            throw failure(ALERT_ILLEGAL_PARAMETER, "the client's key share is not valid");
        }
        final byte[] serverHello = serverHello(randomBytes("server random"), X25519.publicKey(privateKey));
        transcript.add(serverHello);
        writeRecord(CONTENT_HANDSHAKE, serverHello, 0, serverHello.length, 0x0303);
        if (!retried) {
            sendChangeCipherSpec();
        }

        // Key schedule (RFC 8446, 7.1)
        final byte[] zeros = new byte[Sha256.LENGTH];
        final byte[] emptyHash = Sha256.hash(new byte[0]);
        final byte[] earlySecret = Hkdf.extract(zeros, zeros);
        final byte[] handshakeSecret =
            Hkdf.extract(Hkdf.deriveSecret(earlySecret, "derived", emptyHash), shared);
        final byte[] helloHash = transcriptHash();
        final byte[] clientSecret = Hkdf.deriveSecret(handshakeSecret, "c hs traffic", helloHash);
        final byte[] serverSecret = Hkdf.deriveSecret(handshakeSecret, "s hs traffic", helloHash);
        final byte[] masterSecret =
            Hkdf.extract(Hkdf.deriveSecret(handshakeSecret, "derived", emptyHash), zeros);
        setWriteKeys(serverSecret);
        setReadKeys(clientSecret);

        sendHandshake(encryptedExtensions());
        sendHandshake(identity.certificateMessage);
        sendHandshake(certificateVerify());
        sendHandshake(finished(serverSecret));

        final byte[] finishedHash = transcriptHash();
        final byte[] expected = finished(clientSecret);
        setWriteKeys(Hkdf.deriveSecret(masterSecret, "s ap traffic", finishedHash));
        final byte[] answer = nextHandshake();
        if (answer.length != expected.length || !Bytes.equal(answer, 0, expected, 0, expected.length)) {
            throw failure(ALERT_DECRYPT_ERROR, "the client's Finished message is wrong");
        }
        setReadKeys(Hkdf.deriveSecret(masterSecret, "c ap traffic", finishedHash));
        transcript.clear();
    }

    private IOException failure(int alert, String message) {
        try {
            sendAlert(alert);
        } catch (IOException e) {
            // the first error is the one to report
        }
        return new IOException("TLS: " + message);
    }

    private void sendHandshake(byte[] message) throws IOException {
        transcript.add(message);
        writeEncrypted(CONTENT_HANDSHAKE, message, 0, message.length);
    }

    /** For middleboxes (RFC 8446, D.4), after the first message of the server */
    private void sendChangeCipherSpec() throws IOException {
        final byte[] ccs = {1};
        writeRecord(CONTENT_CHANGE_CIPHER_SPEC, ccs, 0, 1, 0x0303);
    }

    private void parseClientHello(byte[] m) throws IOException {
        if ((m[0] & 0xff) != HS_CLIENT_HELLO) {
            throw failure(ALERT_HANDSHAKE_FAILURE, "the client did not start with ClientHello");
        }
        try {
            readClientHello(m);
        } catch (IndexOutOfBoundsException e) {
            throw failure(ALERT_DECODE_ERROR, "the ClientHello is cut off");
        }
    }

    private void readClientHello(byte[] m) throws IOException {
        clientKey = null;
        offersX25519 = false;
        int p = 4 + 2 + 32; // header, version, random
        final int idLength = m[p] & 0xff;
        if (idLength > 32 || p + 1 + idLength + 2 > m.length) {
            throw failure(ALERT_DECODE_ERROR, "the ClientHello is cut off");
        }
        sessionId = Bytes.copy(m, p + 1, idLength);
        p += 1 + idLength;
        final boolean suite = contains16(m, p, m.length, TLS_AES_128_GCM_SHA256);
        p += 2 + Bytes.get16(m, p);
        p += 1 + (m[p] & 0xff); // compression methods
        boolean tls13 = false;
        boolean signature = false;
        // A ClientHello of TLS 1.2 may end here
        final int end = p + 2 <= m.length ? p + 2 + Bytes.get16(m, p) : p;
        if (end > m.length) {
            throw failure(ALERT_DECODE_ERROR, "the ClientHello is cut off");
        }
        p += 2;
        while (p + 4 <= end) {
            final int type = Bytes.get16(m, p);
            final int from = p + 4;
            final int to = from + Bytes.get16(m, p + 2);
            if (to > end) {
                throw failure(ALERT_DECODE_ERROR, "an extension of the ClientHello is too long");
            }
            if (type == EXT_VERSIONS) {
                for (int i = from + 1; i + 2 <= to; i += 2) {
                    tls13 |= Bytes.get16(m, i) == 0x0304;
                }
            } else if (type == EXT_GROUPS) {
                offersX25519 = contains16(m, from, to, GROUP_X25519);
            } else if (type == EXT_SIGNATURES) {
                signature = contains16(m, from, to, ECDSA_P256_SHA256);
            } else if (type == EXT_KEY_SHARE) {
                int i = from + 2;
                while (i + 4 <= to) {
                    final int length = Bytes.get16(m, i + 2);
                    if (Bytes.get16(m, i) == GROUP_X25519 && length == 32 && i + 36 <= to) {
                        clientKey = Bytes.copy(m, i + 4, 32);
                    }
                    i += 4 + length;
                }
            } else if (type == EXT_ALPN) {
                int i = from + 2;
                while (i < to) {
                    final int length = m[i] & 0xff;
                    if (i + 1 + length <= to && "http/1.1".equals(ascii(m, i + 1, length))) {
                        offersHttp11 = true;
                    }
                    i += 1 + length;
                }
            } else if (type == EXT_SERVER_NAME && to - from > 5) {
                final int length = Bytes.get16(m, from + 3);
                if (from + 5 + length <= to) {
                    serverName = ascii(m, from + 5, length);
                }
            }
            p = to;
        }
        if (!tls13) {
            throw failure(ALERT_PROTOCOL_VERSION, "the client does not speak TLS 1.3");
        }
        if (!suite) {
            throw failure(ALERT_HANDSHAKE_FAILURE, "the client does not know TLS_AES_128_GCM_SHA256");
        }
        if (!signature) {
            throw failure(ALERT_HANDSHAKE_FAILURE, "the client does not know ECDSA signatures on P-256");
        }
    }

    /** Is the value in the list of 16 bit numbers at position at, which starts with its length? */
    private static boolean contains16(byte[] m, int at, int limit, int value) {
        final int end = Math.min(limit, at + 2 + Bytes.get16(m, at));
        for (int i = at + 2; i + 2 <= end; i += 2) {
            if (Bytes.get16(m, i) == value) {
                return true;
            }
        }
        return false;
    }

    private static String ascii(byte[] m, int at, int length) {
        final StringBuffer s = new StringBuffer();
        for (int i = 0; i < length; i++) {
            final int c = m[at + i];
            s.append(c > 32 ? (char) c : '?');
        }
        return s.toString();
    }

    private static byte[] helloRetryRandom() {
        return Sha256.hash(new Bytes(32).addAscii("HelloRetryRequest").toArray()); // RFC 8446, 4.1.3
    }

    /** @param key the public key, or null for a HelloRetryRequest */
    private byte[] serverHello(byte[] random, byte[] key) {
        final Bytes h = new Bytes(160);
        h.add8(HS_SERVER_HELLO);
        h.add24(0);
        h.add16(0x0303);
        h.add(random);
        h.add8(sessionId.length).add(sessionId);
        h.add16(TLS_AES_128_GCM_SHA256);
        h.add8(0); // no compression
        final int extensions = h.length();
        h.add16(0);
        h.add16(EXT_VERSIONS).add16(2).add16(0x0304);
        if (key == null) {
            h.add16(EXT_KEY_SHARE).add16(2).add16(GROUP_X25519);
        } else {
            h.add16(EXT_KEY_SHARE).add16(4 + 32).add16(GROUP_X25519).add16(32).add(key);
        }
        h.put16Length(extensions);
        h.put24Length(1);
        return h.toArray();
    }

    private byte[] encryptedExtensions() {
        final Bytes h = new Bytes(32);
        h.add8(HS_ENCRYPTED_EXTENSIONS);
        h.add24(0);
        h.add16(0);
        if (offersHttp11) {
            h.add16(EXT_ALPN).add16(11).add16(9).add8(8).addAscii("http/1.1");
        }
        h.put16Length(4);
        h.put24Length(1);
        return h.toArray();
    }

    private byte[] certificateVerify() {
        final Bytes content = new Bytes(130);
        for (int i = 0; i < 64; i++) {
            content.add8(32);
        }
        content.addAscii("TLS 1.3, server CertificateVerify").add8(0).add(transcriptHash());
        final byte[] signature = Certificates.signatureDer(identity.privateKey, content.toArray());
        final Bytes h = new Bytes(96);
        h.add8(HS_CERTIFICATE_VERIFY).add24(4 + signature.length);
        h.add16(ECDSA_P256_SHA256).add16(signature.length).add(signature);
        return h.toArray();
    }

    /** The Finished message of the side with this traffic secret, for the transcript so far */
    private byte[] finished(byte[] secret) {
        final byte[] key = Hkdf.expandLabel(secret, "finished", new byte[0], 32);
        final Bytes h = new Bytes(36);
        h.add8(HS_FINISHED).add24(32).add(Hkdf.hmac(key, transcriptHash()));
        return h.toArray();
    }
}
