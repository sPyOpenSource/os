package jx.net.tls;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * A TLS 1.3 client (RFC 8446) with one cipher suite, TLS_AES_128_GCM_SHA256, and one key
 * exchange, X25519: what nearly every web server offers.
 *
 * Encrypt first, verify later: the connection is encrypted and the server's Finished message
 * is checked, but the server's certificate is not (no certificate chain, no signature check).
 * That protects against listeners, not against someone in the middle who poses as the server.
 *
 * Int arithmetic only, as the system compiler has no long operations.
 */
public final class TlsClient extends TlsConnection {

    /** The random of a HelloRetryRequest (RFC 8446, 4.1.3) */
    private static final String HELLO_RETRY_RANDOM =
        "cf21ad74e59a6111be1d8c021e65b891c2a211167abb8c5e079e09e2c8a8339c";

    private final String host;
    private int certificateCount;

    /**
     * @param seed at least 32 bytes that nobody can guess, for the keys of this connection
     */
    public TlsClient(InputStream in, OutputStream out, String host, byte[] seed) {
        super(in, out, seed);
        this.host = host;
    }

    /** How many certificates the server sent; they are not checked */
    public int certificateCount() {
        return certificateCount;
    }

    // ---------------------------------------------------------------- handshake

    @Override
    public void handshake() throws IOException {
        final byte[] clientRandom = randomBytes("client random");
        final byte[] sessionId = randomBytes("session id");
        final byte[] privateKey = randomBytes("x25519 key");
        final byte[] publicKey = X25519.publicKey(privateKey);

        final byte[] hello = clientHello(clientRandom, sessionId, publicKey);
        transcript.add(hello);
        writeRecord(CONTENT_HANDSHAKE, hello, 0, hello.length, 0x0301);

        // ServerHello, in the clear
        final byte[] serverHello = nextHandshake();
        if ((serverHello[0] & 0xff) != HS_SERVER_HELLO) {
            throw new IOException("TLS: the server did not answer with ServerHello");
        }
        final byte[] serverPublic = parseServerHello(serverHello);
        transcript.add(serverHello);

        final byte[] shared = X25519.sharedSecret(privateKey, serverPublic);
        if (shared == null) {
            throw new IOException("TLS: the server's key share is not valid");
        }

        // Key schedule (RFC 8446, 7.1)
        final byte[] zeros = new byte[Sha256.LENGTH];
        final byte[] emptyHash = Sha256.hash(new byte[0]);
        final byte[] earlySecret = Hkdf.extract(zeros, zeros);
        final byte[] handshakeSecret =
            Hkdf.extract(Hkdf.deriveSecret(earlySecret, "derived", emptyHash), shared);
        final byte[] helloHash = transcriptHash();
        final byte[] clientHandshakeSecret = Hkdf.deriveSecret(handshakeSecret, "c hs traffic", helloHash);
        final byte[] serverHandshakeSecret = Hkdf.deriveSecret(handshakeSecret, "s hs traffic", helloHash);
        final byte[] masterSecret =
            Hkdf.extract(Hkdf.deriveSecret(handshakeSecret, "derived", emptyHash), zeros);
        setReadKeys(serverHandshakeSecret);

        // EncryptedExtensions, Certificate, CertificateVerify, Finished
        boolean certificateRequested = false;
        while (true) {
            final byte[] message = nextHandshake();
            final int type = message[0] & 0xff;
            if (type == HS_FINISHED) {
                final byte[] finishedKey = Hkdf.expandLabel(serverHandshakeSecret, "finished", new byte[0], 32);
                final byte[] expected = Hkdf.hmac(finishedKey, transcriptHash());
                if (message.length != 4 + 32 || !Bytes.equal(expected, 0, message, 4, 32)) {
                    throw new IOException("TLS: the server's Finished message is wrong");
                }
                transcript.add(message);
                break;
            }
            if (type == HS_CERTIFICATE) {
                parseCertificates(message);
            } else if (type == HS_CERTIFICATE_REQUEST) {
                certificateRequested = true;
            } else if (type != HS_ENCRYPTED_EXTENSIONS && type != HS_CERTIFICATE_VERIFY) {
                throw new IOException("TLS: unexpected handshake message " + type);
            }
            transcript.add(message);
        }

        final byte[] finishedHash = transcriptHash();
        final byte[] clientAppSecret = Hkdf.deriveSecret(masterSecret, "c ap traffic", finishedHash);
        final byte[] serverAppSecret = Hkdf.deriveSecret(masterSecret, "s ap traffic", finishedHash);

        // Middlebox compatibility (RFC 8446, D.4): a ChangeCipherSpec before the first encrypted record
        final byte[] ccs = {1};
        writeRecord(CONTENT_CHANGE_CIPHER_SPEC, ccs, 0, 1, 0x0303);
        setWriteKeys(clientHandshakeSecret);
        if (certificateRequested) {
            // An empty Certificate: no client certificate
            final byte[] empty = {(byte) HS_CERTIFICATE, 0, 0, 4, 0, 0, 0, 0};
            transcript.add(empty);
            writeEncrypted(CONTENT_HANDSHAKE, empty, 0, empty.length);
        }
        final byte[] clientFinishedKey = Hkdf.expandLabel(clientHandshakeSecret, "finished", new byte[0], 32);
        final byte[] verify = Hkdf.hmac(clientFinishedKey, transcriptHash());
        final Bytes finished = new Bytes(36);
        finished.add8(HS_FINISHED).add24(32).add(verify);
        writeEncrypted(CONTENT_HANDSHAKE, finished.array(), 0, finished.length());

        setWriteKeys(clientAppSecret);
        setReadKeys(serverAppSecret);
        transcript.clear();
    }

    private byte[] clientHello(byte[] random, byte[] sessionId, byte[] publicKey) {
        final Bytes h = new Bytes(512);
        h.add8(HS_CLIENT_HELLO);
        final int length = h.length();
        h.add24(0);
        h.add16(0x0303);
        h.add(random);
        h.add8(sessionId.length).add(sessionId);
        h.add16(2).add16(TLS_AES_128_GCM_SHA256);
        h.add8(1).add8(0); // no compression
        final int extensions = h.length();
        h.add16(0);

        // server_name
        if (!isAddress(host)) {
            h.add16(0);
            h.add16(host.length() + 5);
            h.add16(host.length() + 3);
            h.add8(0);
            h.add16(host.length()).addAscii(host);
        }
        // supported_groups: x25519
        h.add16(10).add16(4).add16(2).add16(GROUP_X25519);
        // signature_algorithms: what servers sign with; not checked here
        final int[] signatures = {0x0403, 0x0503, 0x0603, 0x0804, 0x0805, 0x0806, 0x0807, 0x0401, 0x0501, 0x0601};
        h.add16(13).add16(2 + signatures.length * 2).add16(signatures.length * 2);
        for (int i = 0; i < signatures.length; i++) {
            h.add16(signatures[i]);
        }
        // supported_versions: TLS 1.3
        h.add16(43).add16(3).add8(2).add16(0x0304);
        // psk_key_exchange_modes: psk_dhe_ke (some servers want it)
        h.add16(45).add16(2).add8(1).add8(1);
        // key_share: x25519
        h.add16(51).add16(2 + 4 + 32).add16(4 + 32).add16(GROUP_X25519).add16(32).add(publicKey);

        h.put16Length(extensions);
        h.put24Length(length);
        return h.toArray();
    }

    /** @return the server's X25519 public key */
    private byte[] parseServerHello(byte[] m) throws IOException {
        int p = 4 + 2;
        final byte[] random = Bytes.copy(m, p, 32);
        if (Bytes.hex(random).equals(HELLO_RETRY_RANDOM)) {
            throw new IOException("TLS: the server wants another key exchange than X25519");
        }
        p += 32;
        p += 1 + (m[p] & 0xff); // session id
        final int suite = Bytes.get16(m, p);
        p += 2 + 1; // cipher suite, compression
        if (suite != TLS_AES_128_GCM_SHA256) {
            throw new IOException("TLS: the server chose cipher suite " + Integer.toHexString(suite));
        }
        final int end = p + 2 + Bytes.get16(m, p);
        p += 2;
        byte[] key = null;
        boolean tls13 = false;
        while (p + 4 <= end) {
            final int type = Bytes.get16(m, p);
            final int length = Bytes.get16(m, p + 2);
            p += 4;
            if (type == 43 && length == 2 && Bytes.get16(m, p) == 0x0304) {
                tls13 = true;
            } else if (type == 51 && length >= 4) {
                if (Bytes.get16(m, p) != GROUP_X25519 || Bytes.get16(m, p + 2) != 32) {
                    throw new IOException("TLS: the server's key share is not X25519");
                }
                key = Bytes.copy(m, p + 4, 32);
            }
            p += length;
        }
        if (!tls13) {
            throw new IOException("TLS: the server does not speak TLS 1.3");
        }
        if (key == null) {
            throw new IOException("TLS: the server sent no key share");
        }
        return key;
    }

    /** Remembers the subject of the first certificate (not checked) */
    private void parseCertificates(byte[] m) {
        int p = 4;
        p += 1 + (m[p] & 0xff); // request context
        final int end = p + 3 + Bytes.get24(m, p);
        p += 3;
        while (p + 3 <= end && p + 3 <= m.length) {
            final int length = Bytes.get24(m, p);
            p += 3 + length;
            if (p + 2 > m.length) {
                break;
            }
            p += 2 + Bytes.get16(m, p); // extensions of this entry
            certificateCount++;
        }
    }

    private static boolean isAddress(String host) {
        for (int i = 0; i < host.length(); i++) {
            final char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) {
                return false;
            }
        }
        return true;
    }
}
