package jx.net.tls;

/** Who a TLS server is: its certificate, the certificates of the issuers, and the private key */
public final class TlsIdentity {

    final byte[] privateKey;
    /** The Certificate message of the handshake */
    final byte[] certificateMessage;

    /**
     * @param chain DER certificates, the one of the server first
     * @param privateKey the P-256 key that belongs to the first certificate
     */
    public TlsIdentity(byte[][] chain, byte[] privateKey) {
        this.privateKey = privateKey;
        final Bytes b = new Bytes(2048);
        b.add8(TlsConnection.HS_CERTIFICATE);
        b.add24(0);
        b.add8(0); // request context
        b.add24(0);
        for (int i = 0; i < chain.length; i++) {
            b.add24(chain[i].length).add(chain[i]);
            b.add16(0); // no extensions
        }
        b.put24Length(5);
        b.put24Length(1);
        certificateMessage = b.toArray();
    }
}
