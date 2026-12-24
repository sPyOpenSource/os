package jx.devices.pci;

import jx.zero.InitialNaming;
import jx.zero.Ports;
import jx.zero.IRQ;
import jx.zero.FirstLevelIrqHandler;
import AI.AIZeroLogic;

/**
 * Minimal UHCI Host Controller driver.
 * Detects USB devices connected to root hub ports.
 */
public class UHCICore implements FirstLevelIrqHandler {

    /* UHCI Register offsets */
    private static final int USBCMD = 0;
    private static final int USBSTS = 2;
    private static final int USBINTR = 4;
    private static final int USBFRNUM = 6;
    private static final int USBFLBASEADD = 8;
    private static final int USBPORTSC1 = 16;
    private static final int USBPORTSC2 = 18;

    /* USBCMD bits */
    private static final int USBCMD_RS = 0x0001;      /* Run/Stop */
    private static final int USBCMD_HCRESET = 0x0002; /* Host Controller Reset */
    private static final int USBCMD_GRESET = 0x0004;  /* Global Reset */
    private static final int USBCMD_MAXP = 0x0080;    /* Max Packet */

    /* USBSTS bits */
    private static final int USBSTS_USBINT = 0x0001;  /* Interrupt due to IOC */
    private static final int USBSTS_ERROR = 0x0002;   /* Interrupt due to error */
    private static final int USBSTS_RD = 0x0004;      /* Resume Detect */
    private static final int USBSTS_HSE = 0x0008;     /* Host System Error */
    private static final int USBSTS_HCPE = 0x0010;    /* HC Process Error */
    private static final int USBSTS_HCH = 0x0020;     /* HC Halted */

    /* USBINTR bits */
    private static final int USBINTR_IOC = 0x0004;    /* Interrupt On Complete */
    private static final int USBINTR_SP = 0x0008;     /* Short Packet */
    private static final int USBINTR_RESUME = 0x0002; /* Resume */

    /* USBPORTSC bits */
    private static final int USBPORTSC_CCS = 0x0001;  /* Current Connect Status */
    private static final int USBPORTSC_CSC = 0x0002;  /* Connect Status Change */
    private static final int USBPORTSC_PE = 0x0004;   /* Port Enable */
    private static final int USBPORTSC_PEC = 0x0008;  /* Port Enable Change */
    private static final int USBPORTSC_LS = 0x0030;   /* Line Status */
    private static final int USBPORTSC_PR = 0x0200;   /* Port Reset */
    private static final int USBPORTSC_SUSP = 0x1000; /* Suspend */
    private static final int USBPORTSC_LSDA = 0x0100; /* Low Speed Device Attached */

    private final PCIDevice device;
    private final Ports io;
    private final int ioBase;
    private final IRQ irq;
    private int irqNr;

    public UHCICore(PCIDevice device) {
        this.device = device;
        this.io = (Ports)InitialNaming.getInitialNaming().lookup("Ports");
        this.irq = (IRQ)InitialNaming.getInitialNaming().lookup("IRQ");

        /* Get IO base address from BAR0 */
        int baseAddr = device.getBaseAddress(0);
        if (baseAddr == 0) {
            baseAddr = device.getBaseAddress(1);
        }
        /* Clear mask bits - BAR0 for I/O space has bit 0 = 1 (I/O space), bits 1-1 = reserved, bits 2-31 = address */
        this.ioBase = baseAddr & 0xFFFFFFFC;

        /* Skip controllers with invalid base address */
        if (ioBase == 0) {
            System.out.println("UHCICore: Invalid base address, skipping UHCI device");
            return;
        }

        System.out.println("UHCICore: Found UHCI at 0x" + Integer.toHexString(ioBase));

        this.irqNr = device.getInterruptLine() & 0xF;
        System.out.println("UHCICore: IRQ " + irqNr);

        /* Register IRQ handler - if IRQ is already taken (shared IRQ), skip gracefully */
        try {
            AIZeroLogic.createIRQ(irqNr, this);
            irq.installFirstLevelHandler(irqNr, this);
            irq.enableIRQ(irqNr);
        } catch (RuntimeException e) {
            System.out.println("UHCICore: IRQ " + irqNr + " already taken, skipping UHCI device");
            return;
        }

        /* Reset the HC */
        resetHC();

        /* Enable interrupts */
        io.outw_p(ioBase + USBINTR, (short) (USBINTR_IOC | USBINTR_SP | USBINTR_RESUME));

        /* Set frame list base address (we don't use a frame list yet, just set to 0) */
        io.outl_p(ioBase + USBFLBASEADD, 0);

        /* Start the HC */
        setRun(true);

        /* Probe ports for devices */
        probePorts();
    }

    private void resetHC() {
        /* Issue HC reset */
        io.outw_p(ioBase + USBCMD, (short) USBCMD_HCRESET);
        /* Wait for reset to complete */
        for (int i = 0; i < 100000; i++) {
            if ((io.inw_p(ioBase + USBCMD) & USBCMD_HCRESET) == 0) {
                break;
            }
        }
        /* Clear command register */
        io.outw_p(ioBase + USBCMD, (short) 0);
        /* Small delay */
        for (int i = 0; i < 10000; i++) {}
    }

    private void setRun(boolean run) {
        int cmd = io.inw_p(ioBase + USBCMD);
        if (run) {
            cmd |= USBCMD_RS;
        } else {
            cmd &= ~USBCMD_RS;
        }
        io.outw_p(ioBase + USBCMD, (short) cmd);
    }

    @Override
    public void interrupt() {
        int status = io.inw_p(ioBase + USBSTS);
        if (status == 0) {
            return; /* Not our interrupt */
        }
        /* Clear status (write 1 to clear) */
        io.outw_p(ioBase + USBSTS, (short) status);

        if ((status & USBSTS_HCH) != 0) {
            System.out.println("UHCICore: HC Halted");
        }
        if ((status & USBSTS_ERROR) != 0) {
            System.out.println("UHCICore: Error interrupt");
        }
        if ((status & USBSTS_USBINT) != 0) {
            System.out.println("UHCICore: Transfer complete interrupt");
        }

        /* Check port status changes */
        checkPorts();
    }

    private void checkPorts() {
        for (int port = 0; port < 2; port++) {
            int portReg = USBPORTSC1 + (port << 1);
            int sc = io.inw_p(ioBase + portReg);
            System.out.println("UHCICore: Port " + port + " status = 0x" + Integer.toHexString(sc));

            /* Check for connect status change */
            if ((sc & USBPORTSC_CSC) != 0) {
                /* Acknowledge the change by writing 1 */
                io.outw_p(ioBase + portReg, (short) (sc & 0xFFF5 | USBPORTSC_CSC));

                if ((sc & USBPORTSC_CCS) != 0) {
                    System.out.println("UHCICore: Device connected on port " + port);
                    int ls = (sc & USBPORTSC_LSDA) != 0 ? 1 : 0;
                    System.out.println("UHCICore:  Low speed: " + ls);
                    /* Reset the port */
                    resetPort(port);
                }
            }
        }
    }

    private void resetPort(int port) {
        int portReg = USBPORTSC1 + (port << 1);
        /* Set port reset bit */
        io.outw_p(ioBase + portReg, (short) USBPORTSC_PR);
        /* Wait for reset to complete (about 10ms) */
        for (int i = 0; i < 100000; i++) {
            if ((io.inw_p(ioBase + portReg) & USBPORTSC_PR) == 0) {
                break;
            }
        }
        /* Clear port enable change and connect status change */
        int sc = io.inw_p(ioBase + portReg);
        io.outw_p(ioBase + portReg, (short) (sc | USBPORTSC_PEC | USBPORTSC_CSC));

        /* Check result */
        sc = io.inw_p(ioBase + portReg);
        System.out.println("UHCICore: Port " + port + " after reset: 0x" + Integer.toHexString(sc));
        System.out.println("UHCICore:  Port enabled: " + ((sc & USBPORTSC_PE) != 0));
        System.out.println("UHCICore:  Low speed: " + ((sc & USBPORTSC_LSDA) != 0));
    }

    private void probePorts() {
        System.out.println("UHCICore: Probing ports...");
        for (int port = 0; port < 2; port++) {
            int portReg = USBPORTSC1 + (port << 1);
            int sc = io.inw_p(ioBase + portReg);
            System.out.println("UHCICore: Port " + port + " initial status = 0x" + Integer.toHexString(sc));
            if ((sc & USBPORTSC_CCS) != 0) {
                System.out.println("UHCICore: Device already connected on port " + port);
                resetPort(port);
            }
        }
    }
}
