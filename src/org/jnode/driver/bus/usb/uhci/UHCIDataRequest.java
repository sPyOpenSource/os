/*
 * $Id$
 *
 * Copyright (C) 2003-2015 JNode.org
 *
 * This library is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published
 * by the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful, but 
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public 
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this library; If not, write to the Free Software Foundation, Inc., 
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 */
 
package org.jnode.driver.bus.usb.uhci;

import jx.zero.Memory;
import jx.zero.MemoryManager;
import org.jnode.driver.bus.usb.USBConstants;
import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBPacket;
import org.jnode.driver.bus.usb.spi.AbstractUSBDataRequest;

/**
 * @author Ewout Prangsma (epr@users.sourceforge.net)
 */
public class UHCIDataRequest extends AbstractUSBDataRequest implements UHCIRequest, USBConstants {

    /**
     * The TD's for the complete data packet. A shorter transfer uses only the first ones.
     */
    private TransferDescriptor[] tds;

    /**
     * Initialize this instance.
     *
     * @param dataPacket
     */
    public UHCIDataRequest(USBPacket dataPacket) {
        super(dataPacket);
    }

    @Override
    public void createTDs(UHCIPipe pipe) {
        final USBPacket dataPacket = getDataPacket();
        final USBEndPoint ep = pipe.getEndPoint();
        if (dataPacket == null || dataPacket.getSize() == 0 || ep == null) {
            return;
        }
        final int dataPid = (ep.getDescriptor().isDirIn() ? USB_PID_IN : USB_PID_OUT);
        final int maxPacketSize = pipe.getMaxPacketSize();
        final int size = dataPacket.getSize();
        final TransferDescriptor[] tds = new TransferDescriptor[(size + maxPacketSize - 1) / maxPacketSize];
        for (int i = 0; i < tds.length; i++) {
            final int offset = i * maxPacketSize;
            tds[i] = pipe.createTD(dataPid, true, dataPacket.getData(), dataPacket.getOffset() + offset,
                Math.min(size - offset, maxPacketSize), false);
        }
        this.tds = tds;
        resetTDs(pipe);
    }

    /**
     * Set length, data toggle and links of the TD's for the next transfer. Allocates nothing.
     */
    @Override
    public void resetTDs(UHCIPipe pipe) {
        final USBEndPoint ep = pipe.getEndPoint();
        final int maxPacketSize = pipe.getMaxPacketSize();
        int length = getTransferLength();
        for (int i = 0; length > 0; i++) {
            final int curlen = Math.min(length, maxPacketSize);
            final boolean last = (curlen == length);
            tds[i].reuse(ep.getDataToggle(), curlen, last);
            if (last) {
                tds[i].removeLink();
            } else {
                tds[i].setLink(tds[i + 1], false);
            }
            ep.toggle();
            length -= curlen;
        }
    }

    /**
     * @see org.jnode.driver.bus.usb.uhci.UHCIRequest#getFirstTD()
     */
    public final TransferDescriptor getFirstTD() {
        return (tds != null) ? tds[0] : null;
    }
}
