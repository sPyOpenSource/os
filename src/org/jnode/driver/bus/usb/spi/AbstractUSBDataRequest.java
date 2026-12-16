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
 
package org.jnode.driver.bus.usb.spi;

import org.jnode.driver.bus.usb.USBPacket;

/**
 * @author Ewout Prangsma (epr@users.sourceforge.net)
 */
public class AbstractUSBDataRequest extends AbstractUSBRequest {

    private final USBPacket dataPacket;
    private int transferLength;

    /**
     * Initialize this instance
     *
     * @param dataPacket
     */
    public AbstractUSBDataRequest(USBPacket dataPacket) {
        this.dataPacket = dataPacket;
        this.transferLength = (dataPacket != null) ? dataPacket.getSize() : 0;
    }

    /**
     * Use only the first part of the data packet when this request is submitted the next time.
     * Not allowed while the request is active.
     *
     * @param length in bytes, from 1 to the size of the data packet
     */
    public final void setTransferLength(int length) {
        if (length < 1 || length > dataPacket.getSize()) {
            throw new IllegalArgumentException("Invalid transfer length " + length);
        }
        this.transferLength = length;
    }

    public final int getTransferLength() {
        return this.transferLength;
    }

    /**
     * @return Returns the dataPacket.
     */
    public USBPacket getDataPacket() {
        return this.dataPacket;
    }
}
