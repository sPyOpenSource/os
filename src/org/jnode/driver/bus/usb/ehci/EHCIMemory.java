package org.jnode.driver.bus.usb.ehci;

import jx.zero.Memory;
import jx.zero.MemoryManager;

/**
 * A piece of memory that the controller reads and writes, at a physical address with the
 * alignment the EHCI specification asks for. Memory of the system is mapped 1:1, so the start
 * address is also the physical address.
 */
final class EHCIMemory {

    private final Memory mem;
    private final int address;

    EHCIMemory(MemoryManager rm, int size, int alignment) {
        this.mem = rm.allocAligned(size, alignment);
        this.address = mem.getStartAddress();
        if ((address & (alignment - 1)) != 0) {
            throw new RuntimeException("EHCI: memory at 0x" + Integer.toHexString(address)
                + " is not aligned to " + alignment);
        }
        for (int i = 0; i < size / 4; i++) {
            mem.set32(i, 0);
        }
    }

    /** @return the physical address */
    int address() {
        return address;
    }

    /** @param word index of the 32-bit word */
    int get(int word) {
        return mem.get32(word);
    }

    void set(int word, int value) {
        mem.set32(word, value);
    }
}
