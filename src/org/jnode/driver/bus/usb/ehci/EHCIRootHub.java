package org.jnode.driver.bus.usb.ehci;

import org.jnode.driver.bus.usb.USBBus;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBException;
import org.jnode.driver.bus.usb.USBHubAPI;

/**
 * The ports of an EHCI controller. Only high-speed devices stay here: after the reset of a port
 * a full-speed device leaves it disabled, and a low-speed device shows itself before the reset by
 * its line state. Both go to the companion controller of the port, where the UHCI driver finds
 * them (EHCI 1.0, 4.2.2).
 */
final class EHCIRootHub implements USBHubAPI {

    private static final int CONNECTED = 0x0001;
    private static final int CONNECT_CHANGE = 0x0002;
    private static final int ENABLED = 0x0004;
    private static final int ENABLE_CHANGE = 0x0008;
    private static final int OVERCURRENT_CHANGE = 0x0020;
    private static final int RESET = 0x0100;
    private static final int LINE_STATUS = 0x0C00;
    /** Line status K: a low-speed device */
    private static final int LINE_K = 0x0400;
    private static final int POWER = 0x1000;
    private static final int OWNER = 0x2000;
    /** Write 1 to clear: keep them 0 when changing other bits */
    private static final int CHANGES = CONNECT_CHANGE | ENABLE_CHANGE | OVERCURRENT_CHANGE;

    private static final int RESET_TIME = 50;

    private final EHCICore core;
    private final USBBus bus;
    private final int ports;
    private final int companions;
    private final boolean portPower;
    private final USBDevice[] devices;
    private final boolean[] reported;

    EHCIRootHub(EHCICore core, USBBus bus, int ports, int companions, boolean portPower) {
        this.core = core;
        this.bus = bus;
        this.ports = ports;
        this.companions = companions;
        this.portPower = portPower;
        this.devices = new USBDevice[ports];
        this.reported = new boolean[ports];
    }

    void powerPorts() {
        if (!portPower) {
            return;
        }
        for (int port = 0; port < ports; port++) {
            final int sc = core.getPortSC(port);
            if ((sc & POWER) == 0) {
                core.setPortSC(port, (sc & ~CHANGES) | POWER);
            }
        }
        // power on to power good
        core.delay(20);
    }

    @Override
    public USBBus getUSBBus() {
        return bus;
    }

    @Override
    public USBDevice getDevice(int port) {
        testPort(port);
        return devices[port];
    }

    @Override
    public void setDevice(USBDevice dev, int port) {
        testPort(port);
        if (devices[port] != null) {
            throw new IllegalStateException("Cannot overwrite the device at port " + port);
        }
        devices[port] = dev;
    }

    @Override
    public void unsetDevice(int port) {
        testPort(port);
        devices[port] = null;
    }

    @Override
    public int getNumPorts() {
        return ports;
    }

    @Override
    public boolean isPortEnabled(int port) {
        return (sc(port) & ENABLED) != 0;
    }

    @Override
    public void setPortEnabled(int port, boolean enabled) {
        // Only the reset enables a port
        if (!enabled) {
            final int sc = sc(port);
            if ((sc & OWNER) == 0) {
                core.setPortSC(port, sc & ~(CHANGES | ENABLED));
            }
        }
    }

    /**
     * Reset the port. A device that is not high-speed goes to a companion controller; then the
     * port reads as not connected.
     */
    @Override
    public void resetPort(int port) throws USBException {
        int sc = sc(port);
        if ((sc & OWNER) != 0 || (sc & CONNECTED) == 0) {
            return;
        }
        if ((sc & LINE_STATUS) == LINE_K) {
            release(port, "low-speed");
            return;
        }
        core.setPortSC(port, (sc & ~(CHANGES | ENABLED)) | RESET);
        core.delay(RESET_TIME);
        core.setPortSC(port, sc(port) & ~(CHANGES | RESET));
        // The controller ends the reset within 2 ms
        for (int i = 0; i < 20 && (sc(port) & RESET) != 0; i++) {
            core.delay(1);
        }
        core.delay(2);
        sc = sc(port);
        if ((sc & CONNECTED) != 0 && (sc & ENABLED) == 0) {
            release(port, "full-speed");
        }
    }

    private void release(int port, String speed) throws USBException {
        if (companions == 0) {
            if (!reported[port]) {
                reported[port] = true;
                System.out.println("EHCI: port " + port + ": a " + speed
                    + " device, but no companion controller for it");
            }
            throw new USBException("EHCI port " + port + ": " + speed + " device without companion controller");
        }
        core.setPortSC(port, (sc(port) & ~CHANGES) | OWNER);
    }

    @Override
    public boolean isPortConnected(int port) {
        final int sc = sc(port);
        return (sc & CONNECTED) != 0 && (sc & OWNER) == 0;
    }

    @Override
    public boolean isPortConnectionStatusChanged(int port) {
        return (sc(port) & CONNECT_CHANGE) != 0;
    }

    @Override
    public void clearPortConnectionStatusChanged(int port) {
        final int sc = sc(port);
        core.setPortSC(port, (sc & ~CHANGES) | CONNECT_CHANGE);
        if ((sc & CONNECTED) == 0) {
            reported[port] = false;
        }
    }

    @Override
    public boolean isPortConnectedToLowSpeed(int port) {
        return false;
    }

    /** All devices that stay at the ports of this controller are high-speed */
    @Override
    public boolean isPortConnectedToHighSpeed(int port) {
        return true;
    }

    @Override
    public int getPortStatus(int port) {
        return sc(port);
    }

    private int sc(int port) {
        testPort(port);
        return core.getPortSC(port);
    }

    private void testPort(int port) {
        if (port < 0 || port >= ports) {
            throw new IllegalArgumentException("Invalid port " + port);
        }
    }
}
