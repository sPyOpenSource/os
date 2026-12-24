package org.jnode.driver.bus.usb.ehci;

import jx.devices.pci.PCIDevice;
import jx.zero.timer.SleepManager;

import org.jnode.driver.bus.usb.AbstractHostControllerDriver;
import org.jnode.driver.bus.usb.USBHostControllerAPI;

/**
 * Driver for a USB 2.0 (EHCI) host controller.
 */
public class EHCIDriver extends AbstractHostControllerDriver {

    private EHCICore core;

    public EHCIDriver(PCIDevice device, SleepManager sm) {
        core = new EHCICore(device, sm);
    }

    @Override
    protected void claimResources() throws Exception {
    }

    @Override
    protected void releaseResources() {
        core.release();
        core = null;
    }

    @Override
    public USBHostControllerAPI getAPI() {
        return core;
    }

    @Override
    protected String getDevicePrefix() {
        return "usb-ehci";
    }
}
