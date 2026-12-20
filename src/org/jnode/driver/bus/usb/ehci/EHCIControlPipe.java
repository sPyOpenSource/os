package org.jnode.driver.bus.usb.ehci;

import jx.zero.MemoryManager;

import org.jnode.driver.bus.usb.SetupPacket;
import org.jnode.driver.bus.usb.USBControlPipe;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBPacket;
import org.jnode.driver.bus.usb.USBRequest;

final class EHCIControlPipe extends EHCIPipe implements USBControlPipe {

    EHCIControlPipe(EHCICore core, MemoryManager rm, USBDevice device, USBEndPoint ep) {
        super(core, rm, device, ep, USB_ENDPOINT_XFER_CONTROL);
    }

    @Override
    public USBRequest createRequest(SetupPacket setupP, USBPacket dataP) {
        return new EHCIControlRequest(setupP, dataP);
    }
}
