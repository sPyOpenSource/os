package org.jnode.driver.bus.usb.ehci;

import jx.zero.Memory;
import jx.zero.MemoryManager;

/**
 * Queue element transfer descriptor (EHCI 1.0, 3.5): up to {@link #MAX_LENGTH} bytes of one
 * transfer, in packets of the maximum packet size of the endpoint.
 */
final class QTD {

    /** Longest transfer of one qTD: 16 KB starting anywhere fit into its five page pointers */
    static final int MAX_LENGTH = 16384;

    static final int PID_OUT = 0;
    static final int PID_IN = 1;
    static final int PID_SETUP = 2;

    static final int TERMINATE = 1;

    // words
    private static final int NEXT = 0;
    private static final int ALT_NEXT = 1;
    private static final int TOKEN = 2;
    private static final int BUFFER = 3;

    // token
    static final int TOKEN_ACTIVE = 0x80;
    static final int TOKEN_HALTED = 0x40;
    static final int TOKEN_BUFFER_ERROR = 0x20;
    static final int TOKEN_BABBLE = 0x10;
    static final int TOKEN_XACT_ERROR = 0x08;
    static final int TOKEN_MISSED_MICROFRAME = 0x04;
    private static final int TOKEN_CERR_3 = 3 << 10;
    private static final int TOKEN_IOC = 0x8000;
    private static final int TOKEN_DATA1 = 0x80000000;

    /**
     * The 64-bit form (EHCI 1.0, appendix B), which controllers with 64-bit addressing read: five
     * more words with the upper halves of the buffer pointers, which stay 0
     */
    private static final int SIZE = 64;
    private static final int EXT_BUFFER = 8;

    private final EHCIMemory m;
    /** The bytes asked for */
    private int length;

    QTD(MemoryManager rm) {
        this.m = new EHCIMemory(rm, SIZE, 32);
        m.set(NEXT, TERMINATE);
        m.set(ALT_NEXT, TERMINATE);
    }

    int address() {
        return m.address();
    }

    int length() {
        return length;
    }

    void setNext(QTD next) {
        m.set(NEXT, next == null ? TERMINATE : next.address());
    }

    /** Where the controller goes after a short packet */
    void setAltNext(QTD next) {
        m.set(ALT_NEXT, next == null ? TERMINATE : next.address());
    }

    /**
     * Fill in a transfer and make it active, as the last step.
     *
     * @param buffer null for a transfer without data
     */
    void set(int pid, boolean data1, Memory buffer, int offset, int len, boolean ioc) {
        this.length = len;
        if (buffer == null || len == 0) {
            for (int i = 0; i < 5; i++) {
                m.set(BUFFER + i, 0);
            }
        } else {
            final int start = buffer.getStartAddress() + offset;
            m.set(BUFFER, start);
            int page = start & ~0xFFF;
            for (int i = 1; i < 5; i++) {
                page += 4096;
                m.set(BUFFER + i, page);
            }
        }
        for (int i = 0; i < 5; i++) {
            m.set(EXT_BUFFER + i, 0);
        }
        int token = TOKEN_ACTIVE | TOKEN_CERR_3 | (pid << 8) | (len << 16);
        if (ioc) {
            token |= TOKEN_IOC;
        }
        if (data1) {
            token |= TOKEN_DATA1;
        }
        m.set(TOKEN, token);
    }

    /** Takes the transfer back from the controller */
    void deactivate() {
        m.set(TOKEN, m.get(TOKEN) & ~TOKEN_ACTIVE);
    }

    int token() {
        return m.get(TOKEN);
    }

    static boolean isActive(int token) {
        return (token & TOKEN_ACTIVE) != 0;
    }

    static boolean isHalted(int token) {
        return (token & TOKEN_HALTED) != 0;
    }

    /** @return the bytes not transferred */
    static int remaining(int token) {
        return (token >>> 16) & 0x7FFF;
    }

    /** The data toggle of the next packet; the controller writes it back when the qTD is done */
    static boolean isData1(int token) {
        return (token & TOKEN_DATA1) != 0;
    }
}
