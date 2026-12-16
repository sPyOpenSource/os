package org.jnode.driver.bus.usb.ehci;

import java.util.Vector;

import jx.devices.pci.PCIDevice;
import jx.zero.DeviceMemory;
import jx.zero.InitialNaming;
import jx.zero.MemoryManager;
import jx.zero.timer.SleepManager;

import org.jnode.util.NumberUtils;

/**
 * Takes an EHCI (USB 2.0) controller from the BIOS and turns it off, so that its ports
 * go to the companion controllers (UHCI), which this system has a driver for.
 * The devices then run at USB 1.1 speed.
 */
public final class EHCIHandoff {

    /** PCI class code (class, subclass, programming interface) of an EHCI controller */
    public static final int CLASSCODE_EHCI = 0x0c0320;

    // capability registers, as indexes of 32-bit words
    private static final int HCSPARAMS = 1;
    private static final int HCCPARAMS = 2;

    // operational registers, as indexes of 32-bit words
    private static final int USBCMD = 0;
    private static final int USBSTS = 1;
    private static final int USBINTR = 2;
    private static final int CONFIGFLAG = 16;
    private static final int PORTSC = 17;

    private static final int USBCMD_RS = 0x1;
    private static final int USBCMD_HCRESET = 0x2;
    private static final int USBSTS_HALTED = 0x1000;
    private static final int PORTSC_OWNER = 0x2000;
    /** these bits are write-1-to-clear */
    private static final int PORTSC_CHANGES = 0x2A;

    // legacy support capability in the PCI configuration space
    private static final int CAP_LEGACY = 0x01;
    private static final int BIOS_OWNED = 1 << 16;
    private static final int OS_OWNED = 1 << 24;
    /** disables all SMIs and clears the pending ones (these bits are write-1-to-clear) */
    private static final int LEGCTLSTS_OFF = 0xE0000000;

    /** The clock can run some times too fast, so the timeouts are generous. */
    private static final int BIOS_TIMEOUT = 5000;
    private static final int HC_TIMEOUT = 500;

    private static final int PCI_COMMAND_MEMORY = 0x2;

    /**
     * Keeps the mapped registers reachable: the garbage collector of the kernel would
     * free device memory like normal memory, which ends in a panic.
     */
    private static final Vector mapped = new Vector();

    /** The controllers that have given their ports away */
    private static EHCIHandoff[] controllers = new EHCIHandoff[0];

    private final DeviceMemory regs;
    private final int firstPort;
    private final int ports;

    private EHCIHandoff(DeviceMemory regs, int firstPort, int ports) {
        this.regs = regs;
        this.firstPort = firstPort;
        this.ports = ports;
    }

    /**
     * Call this again and again, so that devices that are plugged in later go to the companions
     * too. The CONFIGFLAG should be enough for that, but the EHCI controller of QEMU takes a port
     * back when its device is unplugged.
     */
    public static void keepPortsWithCompanions() {
        for (EHCIHandoff controller : controllers) {
            controller.givePortsAway();
        }
    }

    private void givePortsAway() {
        for (int i = firstPort; i < firstPort + ports; i++) {
            final int status = regs.get32(i);
            if ((status & PORTSC_OWNER) == 0) {
                regs.set32(i, (status & ~PORTSC_CHANGES) | PORTSC_OWNER);
            }
        }
    }

    /**
     * @param dev an EHCI controller
     * @param sleepManager
     * @return false if the ports can not be given to companion controllers
     */
    public static boolean routePortsToCompanions(PCIDevice dev, SleepManager sleepManager) {
        final int bar = dev.getBaseAddress(0) & 0xFFFFFFF0;
        if (bar == 0) {
            System.out.println("EHCI: no memory address");
            return false;
        }
        dev.setCommand((short) (dev.getCommand() | PCI_COMMAND_MEMORY));
        final MemoryManager mm = (MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager");
        final DeviceMemory regs = mm.allocDeviceMemory(bar, 1024);
        mapped.addElement(regs);
        final int cap = regs.get32(0);
        if (cap == 0xFFFFFFFF) {
            System.out.println("EHCI: the controller does not answer");
            return false;
        }

        takeFromBIOS(dev, (regs.get32(HCCPARAMS) >> 8) & 0xFF, sleepManager);

        // Without companions (newer chipsets) there is nobody to give the ports to
        final int companions = (regs.get32(HCSPARAMS) >> 12) & 0xF;
        if (companions == 0) {
            System.out.println("EHCI: no companion controllers");
            return false;
        }

        final int op = (cap & 0xFF) >> 2;
        regs.set32(op + USBINTR, 0);
        regs.set32(op + USBCMD, regs.get32(op + USBCMD) & ~USBCMD_RS);
        waitFor(regs, op + USBSTS, USBSTS_HALTED, USBSTS_HALTED, sleepManager);
        regs.set32(op + USBCMD, USBCMD_HCRESET);
        if (!waitFor(regs, op + USBCMD, USBCMD_HCRESET, 0, sleepManager)) {
            System.out.println("EHCI: reset not finished");
        }
        regs.set32(op + CONFIGFLAG, 0);
        final boolean ok = (regs.get32(op + CONFIGFLAG) & 1) == 0;
        System.out.println("EHCI at 0x" + NumberUtils.hex(bar) + (ok ? ": ports given to " : ": ports NOT given to ")
            + companions + " UHCI controllers");
        if (ok) {
            final EHCIHandoff[] more = new EHCIHandoff[controllers.length + 1];
            System.arraycopy(controllers, 0, more, 0, controllers.length);
            more[controllers.length] = new EHCIHandoff(regs, op + PORTSC, regs.get32(HCSPARAMS) & 0xF);
            controllers = more;
        }
        return ok;
    }

    private static void takeFromBIOS(PCIDevice dev, int offset, SleepManager sleepManager) {
        for (int i = 0; i < 16 && offset >= 0x40; i++) {
            final int reg = offset >> 2;
            int cap = dev.readConfig(reg);
            if ((cap & 0xFF) == CAP_LEGACY) {
                dev.writeConfig(reg, cap | OS_OWNED);
                int time = 0;
                cap = dev.readConfig(reg);
                while ((cap & BIOS_OWNED) != 0 && time < BIOS_TIMEOUT) {
                    sleepManager.mdelay(10);
                    time += 10;
                    cap = dev.readConfig(reg);
                }
                if ((cap & BIOS_OWNED) != 0) {
                    System.out.println("EHCI: the BIOS does not release the controller, taking it");
                    dev.writeConfig(reg, (cap & ~BIOS_OWNED) | OS_OWNED);
                }
                dev.writeConfig(reg + 1, LEGCTLSTS_OFF);
            }
            offset = (cap >> 8) & 0xFF;
        }
    }

    private static boolean waitFor(DeviceMemory regs, int reg, int mask, int value, SleepManager sleepManager) {
        for (int time = 0; time < HC_TIMEOUT; time++) {
            if ((regs.get32(reg) & mask) == value) {
                return true;
            }
            sleepManager.mdelay(1);
        }
        return false;
    }
}
