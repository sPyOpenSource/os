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

import java.util.ArrayList;
import jx.zero.IRQ;
import jx.zero.InitialNaming;
import jx.zero.MemoryManager;

//import org.jnode.driver.DeviceListener;
import org.jnode.driver.bus.usb.EndPointDescriptor;
import org.jnode.driver.bus.usb.USBConstants;
import org.jnode.driver.bus.usb.USBControlPipe;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBPipe;
import org.jnode.driver.bus.usb.USBRequest;

/**
 * List of open pipes.
 *
 * @author Ewout Prangsma (epr@users.sourceforge.net)
 */
public class UHCIPipeManager implements USBConstants {

    /**
     * The resource manager
     */
    private final MemoryManager rm;
    /**
     * The list of pipes
     */
    private final ArrayList<USBPipe> pipes = new ArrayList<>();
    /**
     * The schedule
     */
    private final Schedule schedule;
    /**
     * The controller
     */
    private final UHCICore core;
    /**
     * Protects the list of pipes and the schedule against the interrupt handler
     */
    private final IRQ irq;

    /**
     * Initialize this instance
     */
    public UHCIPipeManager(MemoryManager rm, Schedule schedule, UHCICore core) {
        this.core = core;
        this.rm = rm;
        this.schedule = schedule;
        this.irq = (IRQ) InitialNaming.getInitialNaming().lookup("IRQ");
    }

    /**
     * Create a new default control pipe for a given device.
     *
     * @param device
     * @return The new pipe.
     */
    public USBControlPipe createDefaultControlPipe(USBDevice device) {
        // Add a listener here, so we can close all pipes
        // when the device stops
        //device.addListener(this);

        final QueueHead skelQH;
        if (device.isLowSpeed()) {
            skelQH = schedule.getLowSpeedControlQH();
        } else {
            skelQH = schedule.getHighSpeedControlQH();
        }
        return new UHCIControlPipe(this, rm, device, null, skelQH);
    }

    /**
     * Create a new pipe for a given endpoint.
     *
     * @param endPoint
     * @return The new pipe.
     */
    public USBPipe createPipe(USBEndPoint endPoint) {
        final EndPointDescriptor descr = endPoint.getDescriptor();
        final USBDevice device = endPoint.getDevice();
        final QueueHead skelQH;
        switch (descr.getTransferType()) {
            case USB_ENDPOINT_XFER_CONTROL:
                if (device.isLowSpeed()) {
                    skelQH = schedule.getLowSpeedControlQH();
                } else {
                    skelQH = schedule.getHighSpeedControlQH();
                }
                return new UHCIControlPipe(this, rm, device, endPoint, skelQH);
            case USB_ENDPOINT_XFER_INT:
                skelQH = schedule.getInterruptQH(descr.getInterval());
                return new UHCIDataPipe(this, rm, device, endPoint, skelQH);
            case USB_ENDPOINT_XFER_BULK:
                skelQH = schedule.getBulkQH();
                return new UHCIDataPipe(this, rm, device, endPoint, skelQH);
            default:
                throw new IllegalArgumentException("Unknown/implemented transfer type");
        }
    }

    /**
     * Wait until a request is completed or the time is over.
     */
    final void waitFor(USBRequest request, int timeout) {
        core.waitFor(request, timeout);
    }

    final void disableInterrupts() {
        irq.disableAll();
    }

    final void enableInterrupts() {
        irq.enableAll();
    }

    final void waitForNextFrame() {
        core.delay(1);
    }

    /**
     * Add a pipe to this list. Interrupts must be off.
     *
     * @param pipe
     */
    final synchronized void add(UHCIPipe pipe) {
        pipes.add(pipe);
    }

    /**
     * Remove a pipe from this list. Interrupts must be off.
     *
     * @param pipe
     */
    final synchronized void remove(UHCIPipe pipe) {
        pipes.remove(pipe);
    }

    /**
     * An interrupt has occurred, let all requests in this list process it and remove those request
     * that are ready from the list.
     */
    public synchronized void handleInterrupt() {
        final int max = pipes.size();
        for (int i = 0; i < max; i++) {
            final UHCIPipe pipe = (UHCIPipe) pipes.get(i);
            pipe.handleInterrupt();
        }
    }

    /**
     * Close all pipes of a device that is gone.
     *
     * @param device
     */
    final void closePipes(USBDevice device) {
        UHCIPipe pipe = findPipe(device);
        while (pipe != null) {
            pipe.close();
            pipe = findPipe(device);
        }
    }

    private UHCIPipe findPipe(USBDevice device) {
        UHCIPipe found = null;
        irq.disableAll();
        final int max = pipes.size();
        for (int i = 0; i < max && found == null; i++) {
            final UHCIPipe pipe = (UHCIPipe) pipes.get(i);
            if (pipe.device == device) {
                found = pipe;
            }
        }
        irq.enableAll();
        return found;
    }
}
