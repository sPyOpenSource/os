package jx.net.tls;

import java.util.ArrayList;
import java.util.Vector;

/** X.509 certificates, certificate requests and key files for ECDSA keys on P-256 */
public final class Certificates {

    private static final byte[] OID_EC_PUBLIC_KEY = {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 2, 1};
    private static final byte[] OID_P256 = {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 3, 1, 7};
    private static final byte[] OID_ECDSA_SHA256 = {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 4, 3, 2};
    private static final byte[] OID_EXTENSION_REQUEST =
        {0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 1, 9, 14};
    private static final byte[] OID_ALT_NAME = {0x55, 0x1d, 0x11};
    private static final byte[] OID_COMMON_NAME = {0x55, 4, 3};
    private static final int TAG_DNS = 0x82;
    private static final int TAG_IP = 0x87;

    private Certificates() {
    }

    // ---------------------------------------------------------------- key files

    /** The private key as text for a file: "PRIVATE KEY" (PKCS #8), as certbot writes it */
    public static String privateKeyPem(byte[] privateKey) {
        final byte[] ecKey = Der.sequence(new byte[][] {
            Der.integer(new byte[] {1}),
            Der.value(Der.OCTET_STRING, privateKey),
            Der.value(0xa1, Der.bitString(P256.publicKey(privateKey)))
        });
        return Pem.encode("PRIVATE KEY", Der.sequence(new byte[][] {
            Der.integer(new byte[] {0}), keyAlgorithm(), Der.value(Der.OCTET_STRING, ecKey)
        }));
    }

    /**
     * The private key in a "PRIVATE KEY" or "EC PRIVATE KEY" file.
     * @return 32 bytes, or null if there is no P-256 key in it
     */
    public static byte[] privateKeyFromPem(String text) {
        try {
            byte[] ecKey = null;
            final ArrayList pkcs8 = Pem.decode(text, "PRIVATE KEY");
            if (!pkcs8.isEmpty()) {
                final Der key = new Der((byte[]) pkcs8.get(0)).expect(Der.SEQUENCE).inside();
                key.expect(Der.INTEGER);
                final Der algorithm = key.expect(Der.SEQUENCE).inside();
                if (!same(algorithm.expect(Der.OID).content(), OID_EC_PUBLIC_KEY)
                        || !same(algorithm.expect(Der.OID).content(), OID_P256)) {
                    return null;
                }
                ecKey = key.expect(Der.OCTET_STRING).content();
            } else {
                final ArrayList sec1 = Pem.decode(text, "EC PRIVATE KEY");
                if (sec1.isEmpty()) {
                    return null;
                }
                ecKey = (byte[]) sec1.get(0);
            }
            final Der ec = new Der(ecKey).expect(Der.SEQUENCE).inside();
            ec.expect(Der.INTEGER);
            final byte[] d = ec.expect(Der.OCTET_STRING).content();
            // The curve and the public key follow; the certificate tells whether the key fits
            return P256.isPrivateKey(d) ? d : null;
        } catch (RuntimeException e) {
            return null; // not DER
        }
    }

    // ---------------------------------------------------------------- making

    private static byte[] keyAlgorithm() {
        return Der.sequence(new byte[][] {
            Der.value(Der.OID, OID_EC_PUBLIC_KEY), Der.value(Der.OID, OID_P256)
        });
    }

    private static byte[] publicKeyInfo(byte[] publicKey) {
        return Der.sequence(new byte[][] {keyAlgorithm(), Der.bitString(publicKey)});
    }

    private static byte[] signatureAlgorithm() {
        return Der.sequence(new byte[][] {Der.value(Der.OID, OID_ECDSA_SHA256)});
    }

    /** An ECDSA signature as certificates and TLS want it: SEQUENCE { r, s } */
    public static byte[] signatureDer(byte[] privateKey, byte[] data) {
        final byte[] rs = P256.sign(privateKey, Sha256.hash(data));
        return Der.sequence(new byte[][] {
            Der.integer(Bytes.copy(rs, 0, 32)), Der.integer(Bytes.copy(rs, 32, 32))
        });
    }

    private static byte[] signed(byte[] content, byte[] privateKey) {
        return Der.sequence(new byte[][] {
            content, signatureAlgorithm(), Der.bitString(signatureDer(privateKey, content))
        });
    }

    private static byte[] ascii(String s) {
        return new Bytes(s.length() + 1).addAscii(s).toArray();
    }

    /** The extension with the names of the server; dotted addresses become IP addresses */
    private static byte[] altNames(String[] names) {
        final byte[][] list = new byte[names.length][];
        for (int i = 0; i < names.length; i++) {
            final byte[] address = address(names[i]);
            list[i] = address != null ? Der.value(TAG_IP, address) : Der.value(TAG_DNS, ascii(names[i]));
        }
        return Der.sequence(new byte[][] {
            Der.value(Der.OID, OID_ALT_NAME), Der.value(Der.OCTET_STRING, Der.sequence(list))
        });
    }

    /** The four bytes of an address such as 10.0.2.15, or null */
    private static byte[] address(String s) {
        final byte[] b = new byte[4];
        int part = 0;
        int number = -1;
        for (int i = 0; i <= s.length(); i++) {
            final char c = i < s.length() ? s.charAt(i) : '.';
            if (c >= '0' && c <= '9') {
                number = (number < 0 ? 0 : number * 10) + (c - '0');
                if (number > 255) {
                    return null;
                }
            } else if (c == '.' && number >= 0 && part < 4) {
                b[part++] = (byte) number;
                number = -1;
            } else {
                return null;
            }
        }
        return part == 4 ? b : null;
    }

    /** A certificate request (PKCS #10) for these names */
    public static byte[] request(String[] names, byte[] privateKey) {
        final byte[] extensions = Der.sequence(new byte[][] {altNames(names)});
        final byte[] attribute = Der.sequence(new byte[][] {
            Der.value(Der.OID, OID_EXTENSION_REQUEST), Der.value(Der.SET, extensions)
        });
        return signed(Der.sequence(new byte[][] {
            Der.integer(new byte[] {0}),
            Der.sequence(new byte[0][]), // the names are in the extension
            publicKeyInfo(P256.publicKey(privateKey)),
            Der.value(0xa0, attribute)
        }), privateKey);
    }

    /**
     * A certificate that is signed with its own key.
     * @param serial up to 20 bytes, the first one from 1 to 127
     * @param from first second it is valid, since 1970
     */
    public static byte[] selfSigned(String[] names, byte[] privateKey, byte[] serial, int from, int to) {
        final byte[] name = Der.sequence(new byte[][] {
            Der.value(Der.SET, Der.sequence(new byte[][] {
                Der.value(Der.OID, OID_COMMON_NAME), Der.value(Der.UTF8_STRING, ascii(names[0]))
            }))
        });
        return signed(Der.sequence(new byte[][] {
            Der.value(0xa0, Der.integer(new byte[] {2})), // version 3
            Der.integer(serial),
            signatureAlgorithm(),
            name,
            Der.sequence(new byte[][] {time(from), time(to)}),
            name,
            publicKeyInfo(P256.publicKey(privateKey)),
            Der.value(0xa3, Der.sequence(new byte[][] {altNames(names)}))
        }), privateKey);
    }

    // ---------------------------------------------------------------- reading

    /** What is needed from a certificate */
    public static final class Info {
        /** Seconds since 1970; a time after 2038 is the largest int */
        public int notBefore;
        public int notAfter;
        /** 65 bytes, or null if it is not a P-256 key */
        public byte[] publicKey;
        /** DNS names, in lower case */
        public String[] names = new String[0];
        public boolean selfSigned;
    }

    /** @return null if this is not a certificate */
    public static Info parse(byte[] certificate) {
        try {
            final Info info = new Info();
            final Der content = new Der(certificate).expect(Der.SEQUENCE).inside()
                .expect(Der.SEQUENCE).inside();
            if (content.peek() == 0xa0) {
                content.next(); // version
            }
            content.expect(Der.INTEGER);
            content.expect(Der.SEQUENCE); // signature algorithm
            final byte[] issuer = content.expect(Der.SEQUENCE).encoded();
            final Der validity = content.expect(Der.SEQUENCE).inside();
            int tag = validity.next();
            info.notBefore = parseTime(tag, validity.content());
            tag = validity.next();
            info.notAfter = parseTime(tag, validity.content());
            info.selfSigned = same(issuer, content.expect(Der.SEQUENCE).encoded());
            final Der key = content.expect(Der.SEQUENCE).inside();
            final Der algorithm = key.expect(Der.SEQUENCE).inside();
            if (same(algorithm.expect(Der.OID).content(), OID_EC_PUBLIC_KEY)
                    && same(algorithm.expect(Der.OID).content(), OID_P256)) {
                final byte[] bits = key.expect(Der.BIT_STRING).content();
                info.publicKey = Bytes.copy(bits, 1, bits.length - 1);
            }
            while (content.hasNext()) {
                if (content.next() == 0xa3) {
                    readExtensions(content.inside().expect(Der.SEQUENCE).inside(), info);
                }
            }
            return info;
        } catch (RuntimeException e) {
            return null; // not DER, or cut off
        }
    }

    private static void readExtensions(Der extensions, Info info) {
        while (extensions.hasNext()) {
            final Der extension = extensions.expect(Der.SEQUENCE).inside();
            if (!same(extension.expect(Der.OID).content(), OID_ALT_NAME)) {
                continue;
            }
            if (extension.peek() == Der.BOOLEAN) {
                extension.next(); // critical
            }
            final Der list = new Der(extension.expect(Der.OCTET_STRING).content())
                .expect(Der.SEQUENCE).inside();
            final Vector names = new Vector();
            while (list.hasNext()) {
                if (list.next() == TAG_DNS) {
                    names.addElement(new String(list.content()).toLowerCase());
                }
            }
            info.names = new String[names.size()];
            for (int i = 0; i < info.names.length; i++) {
                info.names[i] = (String) names.elementAt(i);
            }
        }
    }

    private static boolean same(byte[] a, byte[] b) {
        return a.length == b.length && Bytes.equal(a, 0, b, 0, a.length);
    }

    // ---------------------------------------------------------------- time

    private static void addNumber(Bytes b, int n) {
        b.add8('0' + n / 10 % 10).add8('0' + n % 10);
    }

    /** UTCTime, for the years up to 2049 */
    private static byte[] time(int seconds) {
        final int[] date = date(seconds / 86400);
        final int inDay = seconds % 86400;
        final Bytes b = new Bytes(16);
        addNumber(b, date[0] % 100);
        addNumber(b, date[1]);
        addNumber(b, date[2]);
        addNumber(b, inDay / 3600);
        addNumber(b, inDay / 60 % 60);
        addNumber(b, inDay % 60);
        b.add8('Z');
        return Der.value(Der.UTC_TIME, b.toArray());
    }

    private static int parseTime(int tag, byte[] text) {
        final int yearDigits = tag == Der.GENERALIZED_TIME ? 4 : 2;
        int year = 0;
        for (int i = 0; i < yearDigits; i++) {
            year = year * 10 + (text[i] - '0');
        }
        if (yearDigits == 2) {
            year += year < 50 ? 2000 : 1900;
        }
        if (year >= 2038) {
            return 0x7fffffff;
        }
        if (year < 1970) {
            return 0;
        }
        final int[] n = new int[5]; // month, day, hour, minute, second
        for (int i = 0; i < 5; i++) {
            n[i] = (text[yearDigits + 2 * i] - '0') * 10 + (text[yearDigits + 2 * i + 1] - '0');
        }
        return days(year, n[0], n[1]) * 86400 + n[2] * 3600 + n[3] * 60 + n[4];
    }

    /** Days since 1970-01-01 (H. Hinnant), with the year starting on March 1 */
    private static int days(int year, int month, int day) {
        final int y = month <= 2 ? year - 1 : year;
        final int era = y / 400;
        final int yoe = y - era * 400;
        final int doy = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + day - 1;
        return era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468;
    }

    /** Year, month and day of a day since 1970-01-01 */
    private static int[] date(int days) {
        final int z = days + 719468;
        final int era = z / 146097;
        final int doe = z - era * 146097;
        final int yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        final int doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        final int mp = (5 * doy + 2) / 153;
        final int[] r = new int[3];
        r[1] = mp < 10 ? mp + 3 : mp - 9;
        r[0] = yoe + era * 400 + (r[1] <= 2 ? 1 : 0);
        r[2] = doy - (153 * mp + 2) / 5 + 1;
        return r;
    }

    /** "2026-12-22", for messages */
    public static String dateString(int seconds) {
        final int[] d = date(seconds / 86400);
        return d[0] + (d[1] < 10 ? "-0" : "-") + d[1] + (d[2] < 10 ? "-0" : "-") + d[2];
    }
}
