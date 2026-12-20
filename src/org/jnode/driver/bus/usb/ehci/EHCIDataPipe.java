package org.jnode.driver.bus.usb.ehci;

import jx.zero.MemoryManager;

import org.jnode.driver.bus.usb.USBDataPipe;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBPacket;
import org.jnode.driver.bus.usb.USBRequest;

final class EHCIDataPipe extends EHCIPipe implements USBDataPipe {

    EHCIDataPipe(EHCICore core, MemoryManager rm, USBDevice device, USBEndPoint ep) {
        super(core, rm, device, ep, ep.getDescriptor().getTransferType());
    }

    @Override
    public USBRequest createRequest(USBPacket dataP) {
        return new EHCIDataRequest(dataP);
    }
}
