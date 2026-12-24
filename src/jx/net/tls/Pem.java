package jx.net.tls;

import java.util.ArrayList;

/** PEM text (RFC 7468): the format of certificate and key files */
public final class Pem {

    private Pem() {
    }

    public static String encode(String label, byte[] der) {
        final StringBuffer s = new StringBuffer();
        s.append("-----BEGIN ").append(label).append("-----\n");
        final String text = Base64.encode(der);
        for (int i = 0; i < text.length(); i += 64) {
            s.append(text.substring(i, Math.min(i + 64, text.length()))).append('\n');
        }
        s.append("-----END ").append(label).append("-----\n");
        return s.toString();
    }

    /** The contents (byte[]) of all blocks with this label */
    public static ArrayList decode(String text, String label) {
        final ArrayList blocks = new ArrayList();
        final String begin = "-----BEGIN " + label + "-----";
        final String end = "-----END " + label + "-----";
        int at = text.indexOf(begin);
        while (at >= 0) {
            final int from = at + begin.length();
            final int to = text.indexOf(end, from);
            if (to < 0) {
                break;
            }
            blocks.add(Base64.decode(text.substring(from, to)));
            at = text.indexOf(begin, to);
        }
        return blocks;
    }
}
