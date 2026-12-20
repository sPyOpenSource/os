package org.jnode.driver.bus.usb.ehci;

import jx.zero.MemoryManager;

/**
 * Queue head (EHCI 1.0, 3.6): one endpoint in the asynchronous or the periodic schedule, with the
 * overlay area in which the controller works on the current qTD.
 */
final class QH {

    // words
    private static final int LINK = 0;
    private static final int CHARACTERISTICS = 1;
    private static final int CAPABILITIES = 2;
    private static final int CURRENT = 3;
    private static final int OVERLAY_NEXT = 4;
    private static final int OVERLAY_ALT_NEXT = 5;
    private static final int OVERLAY_TOKEN = 6;
    private static final int OVERLAY_BUFFER = 7;
    /**
     * The 64-bit form (EHCI 1.0, appendix B), which controllers with 64-bit addressing read: the
     * upper halves of the overlay buffer pointers, which stay 0
     */
    private static final int SIZE = 96;
    private static final int OVERLAY_EXT_BUFFER = 12;

    private static final int TYPE_QH = 2;

    /** Characteristics: head of reclamation list */
    static final int HEAD = 1 << 15;
    /** Characteristics: the data toggle comes from the qTDs */
    static final int DTC = 1 << 14;

    private final EHCIMemory m;
    /** The next queue head in the list of the driver, like the link of the controller */
    QH next;

    QH(MemoryManager rm) {
        this.m = new EHCIMemory(rm, SIZE, 32);
        m.set(LINK, QTD.TERMINATE);
        m.set(OVERLAY_NEXT, QTD.TERMINATE);
        m.set(OVERLAY_ALT_NEXT, QTD.TERMINATE);
    }

    int address() {
        return m.address();
    }

    /** The controller goes on with this queue head */
    void link(QH qh) {
        this.next = qh;
        m.set(LINK, qh == null ? QTD.TERMINATE : (qh.address() | TYPE_QH));
    }

    void setEndpoint(int characteristics, int capabilities) {
        m.set(CHARACTERISTICS, characteristics);
        m.set(CAPABILITIES, capabilities);
    }

    /** A queue head the controller looks at but never executes */
    void setHalted() {
        m.set(OVERLAY_TOKEN, QTD.TOKEN_HALTED);
    }

    /** Only while the queue head is idle (no active overlay) or not in a schedule */
    void start(QTD first) {
        m.set(CURRENT, 0);
        for (int i = 0; i < 5; i++) {
            m.set(OVERLAY_EXT_BUFFER + i, 0);
        }
        m.set(OVERLAY_ALT_NEXT, QTD.TERMINATE);
        m.set(OVERLAY_NEXT, first.address());
        // not active, not halted: the controller fetches the next qTD
        m.set(OVERLAY_TOKEN, 0);
    }

    /** Only while the queue head is not in a schedule */
    void clear() {
        m.set(OVERLAY_NEXT, QTD.TERMINATE);
        m.set(OVERLAY_ALT_NEXT, QTD.TERMINATE);
        m.set(OVERLAY_TOKEN, 0);
        m.set(CURRENT, 0);
        for (int i = 0; i < 5; i++) {
            m.set(OVERLAY_BUFFER + i, 0);
            m.set(OVERLAY_EXT_BUFFER + i, 0);
        }
    }
}
