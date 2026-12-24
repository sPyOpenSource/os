package org.jnode.driver.bus.usb.ehci;

import java.util.Vector;

import AI.AIZeroLogic;
import AI.Models.IRQHandler;
import jx.devices.pci.PCIDevice;
import jx.zero.Clock;
import jx.zero.DeviceMemory;
import jx.zero.FirstLevelIrqHandler;
import jx.zero.IRQ;
import jx.zero.InitialNaming;
import jx.zero.MemoryManager;
import jx.zero.timer.SleepManager;

import org.jnode.driver.bus.usb.EndPointDescriptor;
import org.jnode.driver.bus.usb.USBBus;
import org.jnode.driver.bus.usb.USBConstants;
import org.jnode.driver.bus.usb.USBControlPipe;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBHostControllerAPI;
import org.jnode.driver.bus.usb.USBHubAPI;
import org.jnode.driver.bus.usb.USBPipe;
import org.jnode.driver.bus.usb.USBRequest;
import org.jnode.util.NumberUtils;

/**
 * USB 2.0 host controller (EHCI 1.0): control and bulk transfers in the asynchronous schedule,
 * interrupt transfers in the periodic schedule, once per frame. Full- and low-speed devices at
 * the root ports go to the companion controllers (UHCI or OHCI), if there are any; behind a
 * high-speed hub they get split transactions. No isochronous transfers.
 */
public final class EHCICore implements USBHostControllerAPI, FirstLevelIrqHandler, USBConstants {

    // capability registers, as indexes of 32-bit words
    private static final int HCSPARAMS = 1;
    private static final int HCCPARAMS = 2;
    // operational registers, as indexes of 32-bit words from the start of them
    private static final int USBCMD = 0;
    private static final int USBSTS = 1;
    private static final int USBINTR = 2;
    private static final int FRINDEX = 3;
    private static final int CTRLDSSEGMENT = 4;
    private static final int PERIODICLISTBASE = 5;
    private static final int ASYNCLISTADDR = 6;
    private static final int CONFIGFLAG = 16;
    private static final int PORTSC = 17;

    private static final int CMD_RUN = 0x01;
    private static final int CMD_RESET = 0x02;
    private static final int CMD_PERIODIC = 0x10;
    private static final int CMD_ASYNC = 0x20;
    private static final int CMD_DOORBELL = 0x40;
    /** Interrupt threshold: at most one interrupt every 8 microframes (1 ms) */
    private static final int CMD_ITC_1MS = 8 << 16;

    static final int STS_INT = 0x01;
    static final int STS_ERRINT = 0x02;
    private static final int STS_PORT_CHANGE = 0x04;
    private static final int STS_ROLLOVER = 0x08;
    private static final int STS_SYSTEM_ERROR = 0x10;
    private static final int STS_DOORBELL = 0x20;
    private static final int STS_HALTED = 0x1000;
    private static final int STS_EVENTS = STS_INT | STS_ERRINT | STS_PORT_CHANGE | STS_ROLLOVER | STS_SYSTEM_ERROR;

    private static final int PCI_COMMAND_MEMORY = 0x2;
    private static final int PCI_COMMAND_MASTER = 0x4;

    private static final int FRAMES = 1024;
    private static final int HC_TIMEOUT = 500;
    /** No interrupt for so long while one is pending: poll instead */
    private static final int LOST_IRQ_TIME = 100;
    private static final int CHARACTERISTICS_HIGH_SPEED = 2 << 12;

    private final PCIDevice device;
    private final SleepManager sleepManager;
    private final MemoryManager rm;
    private final Clock clock;
    private final IRQ irq;
    private final DeviceMemory regs;
    private final int op;
    private final int bar;
    private final int ports;
    private final int companions;
    private final USBBus bus;
    private final EHCIRootHub rootHub;
    /** Head of the asynchronous ring; never executed */
    private final QH asyncHead;
    /**
     * Anchor of the list of interrupt queue heads, only in the driver: the frame list points to
     * the first of them (a queue head without S-mask must not be in the periodic schedule)
     */
    private final QH periodicHead;
    private final EHCIMemory frameList;
    private final Vector pipes = new Vector();
    private boolean polling;
    private boolean systemErrorReported;

    public EHCICore(PCIDevice device, SleepManager sleepManager) {
        this.device = device;
        this.sleepManager = sleepManager;
        this.rm = (MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager");
        this.clock = (Clock) InitialNaming.getInitialNaming().lookup("Clock");
        this.irq = (IRQ) InitialNaming.getInitialNaming().lookup("IRQ");
        this.bar = device.getBaseAddress(0) & 0xFFFFFFF0;
        if (bar == 0) {
            throw new RuntimeException("EHCI: no memory address");
        }
        device.setCommand((short) (device.getCommand() | PCI_COMMAND_MEMORY | PCI_COMMAND_MASTER));
        this.regs = rm.allocDeviceMemory(bar, 1024);
        final int cap = regs.get32(0);
        if (cap == 0xFFFFFFFF) {
            throw new RuntimeException("EHCI: the controller does not answer");
        }
        this.op = (cap & 0xFF) >> 2;
        final int hcs = regs.get32(HCSPARAMS);
        final int hcc = regs.get32(HCCPARAMS);
        this.ports = hcs & 0xF;
        this.companions = (hcs >> 12) & 0xF;
        EHCIHandoff.takeFromBIOS(device, (hcc >> 8) & 0xFF, sleepManager);

        // Stop and reset
        setOp(USBINTR, 0);
        setOp(USBCMD, getOp(USBCMD) & ~CMD_RUN);
        waitFor(USBSTS, STS_HALTED, STS_HALTED);
        setOp(USBCMD, CMD_RESET);
        if (!waitFor(USBCMD, CMD_RESET, 0)) {
            throw new RuntimeException("EHCI: reset not finished");
        }
        if ((hcc & 1) != 0) {
            // 64-bit addresses: all structures are below 4 GB
            setOp(CTRLDSSEGMENT, 0);
        }

        // The schedules
        asyncHead = new QH(rm);
        asyncHead.setEndpoint(QH.HEAD | CHARACTERISTICS_HIGH_SPEED, 1 << 30);
        asyncHead.setHalted();
        asyncHead.link(asyncHead);
        periodicHead = new QH(rm);
        frameList = new EHCIMemory(rm, FRAMES * 4, 4096);
        updateFrameList();
        setOp(PERIODICLISTBASE, frameList.address());
        setOp(ASYNCLISTADDR, asyncHead.address());

        this.bus = new USBBus(device, this);
        this.rootHub = new EHCIRootHub(this, bus, ports, companions, (hcs & 0x10) != 0);

        // The interrupt, often shared with the companion controllers
        final int irqNr = device.getInterruptLine() & 0xF;
        AIZeroLogic.createIRQ(irqNr, this);
        if (IRQHandler.first(irqNr)) {
            irq.installFirstLevelHandler(irqNr, new IRQHandler(irqNr));
            irq.enableIRQ(irqNr);
        }

        // Go: frame list of 1024 entries, both schedules on
        setOp(USBSTS, getOp(USBSTS) & (STS_EVENTS | STS_DOORBELL));
        setOp(USBCMD, CMD_ITC_1MS | CMD_ASYNC | CMD_PERIODIC | CMD_RUN);
        if (!waitFor(USBSTS, STS_HALTED, 0)) {
            throw new RuntimeException("EHCI: the controller does not start");
        }
        // From now on the ports belong to this controller, not to the companions
        setOp(CONFIGFLAG, 1);
        sleepManager.mdelay(5);
        rootHub.powerPorts();
        setOp(USBINTR, STS_INT | STS_ERRINT | STS_SYSTEM_ERROR);
        System.out.println("EHCI at 0x" + NumberUtils.hex(bar) + ": " + ports + " ports, "
            + (companions == 0 ? "no companion controllers" : companions + " companion controllers")
            + ", IRQ " + irqNr);
    }

    public void release() {
        setOp(USBINTR, 0);
        setOp(USBCMD, getOp(USBCMD) & ~(CMD_RUN | CMD_ASYNC | CMD_PERIODIC));
        waitFor(USBSTS, STS_HALTED, STS_HALTED);
        // The ports go back to the companions
        setOp(CONFIGFLAG, 0);
    }

    final int getOp(int reg) {
        return regs.get32(op + reg);
    }

    final void setOp(int reg, int value) {
        regs.set32(op + reg, value);
    }

    final int getPortSC(int port) {
        return regs.get32(op + PORTSC + port);
    }

    final void setPortSC(int port, int value) {
        regs.set32(op + PORTSC + port, value);
    }

    private boolean waitFor(int reg, int mask, int value) {
        for (int time = 0; time < HC_TIMEOUT; time++) {
            if ((getOp(reg) & mask) == value) {
                return true;
            }
            sleepManager.mdelay(1);
        }
        return false;
    }

    // ---------------------------------------------------------------- USBHostControllerAPI

    @Override
    public USBControlPipe createDefaultControlPipe(USBDevice dev) {
        return new EHCIControlPipe(this, rm, dev, null);
    }

    @Override
    public USBPipe createPipe(USBEndPoint endPoint) {
        final EndPointDescriptor descr = endPoint.getDescriptor();
        final USBDevice dev = endPoint.getDevice();
        switch (descr.getTransferType()) {
            case USB_ENDPOINT_XFER_CONTROL:
                return new EHCIControlPipe(this, rm, dev, endPoint);
            case USB_ENDPOINT_XFER_INT:
            case USB_ENDPOINT_XFER_BULK:
                return new EHCIDataPipe(this, rm, dev, endPoint);
            default:
                throw new IllegalArgumentException("EHCI: isochronous transfers are not supported");
        }
    }

    @Override
    public void closePipes(USBDevice dev) {
        EHCIPipe pipe = findPipe(dev);
        while (pipe != null) {
            pipe.close();
            pipe = findPipe(dev);
        }
    }

    private EHCIPipe findPipe(USBDevice dev) {
        EHCIPipe found = null;
        irq.disableAll();
        for (int i = 0; i < pipes.size() && found == null; i++) {
            final EHCIPipe pipe = (EHCIPipe) pipes.elementAt(i);
            if (pipe.device == dev) {
                found = pipe;
            }
        }
        irq.enableAll();
        return found;
    }

    @Override
    public USBHubAPI getRootHUB() {
        return rootHub;
    }

    @Override
    public boolean needsPolling() {
        return polling;
    }

    @Override
    public void poll() {
        // Listeners expect that nothing interrupts them, as in the interrupt handler
        irq.disableAll();
        try {
            interrupt();
        } finally {
            irq.enableAll();
        }
    }

    /** Waits for microframes, which the controller counts in FRINDEX, 8 in a millisecond */
    @Override
    public void delay(int ms) {
        final int start = clock.getTimeInMillis();
        int last = getOp(FRINDEX) & 0x3FFF;
        int elapsed = 0;
        final int target = ms * 8;
        while (elapsed <= target) {
            final int now = getOp(FRINDEX) & 0x3FFF;
            elapsed += (now - last) & 0x3FFF;
            last = now;
            if (clock.getTimeInMillis() - start > ms * 20 + 20) {
                return; // the controller does not run
            }
        }
    }

    // ---------------------------------------------------------------- interrupts

    @Override
    public void interrupt() {
        final int status = getOp(USBSTS) & STS_EVENTS;
        if (status == 0) {
            return; // a shared interrupt, for another controller
        }
        setOp(USBSTS, status);
        if ((status & STS_SYSTEM_ERROR) != 0 && !systemErrorReported) {
            systemErrorReported = true;
            System.out.println("EHCI at 0x" + NumberUtils.hex(bar)
                + ": host system error (a bad memory access), the controller stopped");
        }
        final int max = pipes.size();
        for (int i = 0; i < max && i < pipes.size(); i++) {
            ((EHCIPipe) pipes.elementAt(i)).handleInterrupt();
        }
    }

    final void waitFor(USBRequest request, int timeout) {
        final int start = clock.getTimeInMillis();
        int pendingSince = start;
        while (!request.isCompleted()) {
            final int now = clock.getTimeInMillis();
            if (now - start >= timeout) {
                return;
            }
            final int status = getOp(USBSTS);
            if ((status & STS_HALTED) != 0) {
                // The controller has stopped: do not wait for nothing
                poll();
                return;
            }
            if ((status & (STS_INT | STS_ERRINT)) == 0) {
                pendingSince = now;
            } else if (polling) {
                poll();
            } else if (now - pendingSince > LOST_IRQ_TIME) {
                System.out.println("EHCI: no interrupts, polling instead");
                polling = true;
            }
        }
    }

    final void disableInterrupts() {
        irq.disableAll();
    }

    final void enableInterrupts() {
        irq.enableAll();
    }

    final void addPipe(EHCIPipe pipe) {
        pipes.addElement(pipe);
    }

    final void removePipe(EHCIPipe pipe) {
        pipes.removeElement(pipe);
    }

    // ---------------------------------------------------------------- schedules

    /** Put a queue head into a schedule, after the head of it */
    final void link(QH qh, boolean periodic) {
        final QH head = periodic ? periodicHead : asyncHead;
        irq.disableAll();
        qh.link(head.next);
        head.link(qh);
        if (periodic) {
            updateFrameList();
        }
        irq.enableAll();
    }

    /** Every frame starts with the first interrupt queue head, or with nothing */
    private void updateFrameList() {
        final QH first = periodicHead.next;
        final int entry = (first == null) ? QTD.TERMINATE : (first.address() | 2);
        for (int i = 0; i < FRAMES; i++) {
            frameList.set(i, entry);
        }
    }

    /** Stopped after a host system error: no request finishes any more */
    final boolean isDead() {
        return (getOp(USBSTS) & STS_HALTED) != 0;
    }

    /**
     * Take a queue head out of a schedule, and wait until the controller does not use it any
     * more: the doorbell for the asynchronous one, a frame for the periodic one.
     */
    final void unlink(QH qh, boolean periodic) {
        final QH head = periodic ? periodicHead : asyncHead;
        boolean found = false;
        irq.disableAll();
        QH prev = head;
        while (prev.next != null && prev.next != head) {
            if (prev.next == qh) {
                prev.link(qh.next);
                if (periodic && prev == periodicHead) {
                    updateFrameList();
                }
                found = true;
                break;
            }
            prev = prev.next;
        }
        irq.enableAll();
        if (!found) {
            return;
        }
        if (periodic) {
            delay(2);
        } else {
            ringDoorbell();
        }
    }

    private void ringDoorbell() {
        if ((getOp(USBSTS) & STS_HALTED) != 0) {
            return;
        }
        setOp(USBCMD, getOp(USBCMD) | CMD_DOORBELL);
        final int start = clock.getTimeInMillis();
        while ((getOp(USBSTS) & STS_DOORBELL) == 0) {
            if (clock.getTimeInMillis() - start > 100) {
                return;
            }
        }
        setOp(USBSTS, STS_DOORBELL);
    }
}
