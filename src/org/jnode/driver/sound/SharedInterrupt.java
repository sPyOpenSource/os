package org.jnode.driver.sound;

import AI.AIZeroLogic;
import AI.Models.IRQHandler;
import jx.devices.pci.PCIDevice;
import jx.zero.Debug;
import jx.zero.FirstLevelIrqHandler;
import jx.zero.IRQ;
import jx.zero.InitialNaming;

/** The interrupt line of a PCI device, which other drivers can use as well. */
public final class SharedInterrupt implements FirstLevelIrqHandler {

    private final FirstLevelIrqHandler first;
    private final FirstLevelIrqHandler second;

    /** Two handlers in one place of the table */
    private SharedInterrupt(FirstLevelIrqHandler first, FirstLevelIrqHandler second) {
        this.first = first;
        this.second = second;
    }

    @Override
    public void interrupt() {
        first.interrupt();
        second.interrupt();
    }

    /**
     * Install a handler.
     *
     * @return false if it cannot be called; then the device must not interrupt at all, because
     *         nobody would end the interrupt
     */
    public static boolean install(PCIDevice device, FirstLevelIrqHandler handler) {
        final int line = device.getInterruptLine() & 0xFF;
        if (line == 0 || line >= AIZeroLogic.handlers.length) {
            return false;
        }
        final FirstLevelIrqHandler[] handlers = AIZeroLogic.handlers[line];
        final int last = handlers.length - 1;
        if (handlers[last] != null) {
            // createIRQ() ignores a handler when the table is full, as with a network card and
            // several USB controllers at the line
            handlers[last] = new SharedInterrupt(handlers[last], handler);
            return true;
        }
        AIZeroLogic.createIRQ(line, handler);
        if (!IRQHandler.first(line)) {
            return true;
        }
        try {
            final IRQ irq = (IRQ) InitialNaming.getInitialNaming().lookup("IRQ");
            irq.installFirstLevelHandler(line, new IRQHandler(line));
            irq.enableIRQ(line);
            return true;
        } catch (Throwable t) {
            Debug.out.println("Sound: IRQ " + line + " belongs to another driver: " + t.getMessage());
            return false;
        }
    }
}
