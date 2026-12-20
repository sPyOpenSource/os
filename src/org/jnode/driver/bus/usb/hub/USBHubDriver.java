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

package org.jnode.driver.bus.usb.hub;

import jx.zero.Clock;
import jx.zero.InitialNaming;

import org.jnode.driver.bus.usb.SetupPacket;
import org.jnode.driver.bus.usb.USBBus;
import org.jnode.driver.bus.usb.USBControlPipe;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBException;
import org.jnode.driver.bus.usb.USBHostControllerAPI;
import org.jnode.driver.bus.usb.USBHubAPI;
import org.jnode.driver.bus.usb.USBRequest;

/**
 * The ports of a USB hub device (USB 2.0, chapter 11), through hub class requests on its
 * default control pipe. Changes are found by asking for the status of the ports again and again,
 * not through the status change endpoint of the hub.
 *
 * @author Ewout Prangsma (epr@users.sourceforge.net)
 */
public class USBHubDriver implements USBHubAPI, USBHubConstants {

    /** The reset of a port takes 10 to 20 ms */
    private static final int RESET_TIMEOUT = 500;

    private final USBDevice dev;
    private final USBHostControllerAPI hc;
    private final HubDescriptor descr;
    private final int nrPorts;
    private final USBDevice[] devices;
    private final PortStatus statusData = new PortStatus();
    /** GET_STATUS for each port, made once: every new request costs memory objects */
    private final USBRequest[] statusRequests;
    /** The port whose status is in statusData, -1 if none; until the next change of a port */
    private int statusPort = -1;
    private final Clock clock;
    private int statusTime;
    /** The status of a port is good for so long: the monitor asks twice in a row */
    private static final int STATUS_VALID = 20;

    /**
     * Read the hub descriptor and power the ports.
     *
     * @param dev the hub, with its configuration set
     * @param hc the controller of the bus
     */
    public USBHubDriver(USBDevice dev, USBHostControllerAPI hc) throws USBException {
        this.dev = dev;
        this.hc = hc;
        this.descr = new HubDescriptor();
        dev.readDescriptor(USB_RT_HUB, USB_DT_HUB, 0, 0, -1, descr);
        this.nrPorts = descr.getNumPorts();
        this.devices = new USBDevice[nrPorts];
        this.statusRequests = new USBRequest[nrPorts];
        this.clock = (Clock) InitialNaming.getInitialNaming().lookup("Clock");
        powerOn();
    }

    /** @return the hub device */
    public USBDevice getHubDevice() {
        return dev;
    }

    @Override
    public void clearPortConnectionStatusChanged(int port) throws USBException {
        testPort(port);
        clearPortFeature(port, USB_PORT_FEAT_C_CONNECTION);
    }

    @Override
    public USBDevice getDevice(int port) {
        testPort(port);
        return this.devices[port];
    }

    @Override
    public int getNumPorts() {
        return nrPorts;
    }

    @Override
    public int getPortStatus(int port) throws USBException {
        readPortStatus(port, statusData);
        return (statusData.getPortStatus() << 16) | (statusData.getPortChange() & 0xFFFF);
    }

    @Override
    public USBBus getUSBBus() {
        return dev.getUSBBus();
    }

    @Override
    public boolean isPortConnected(int port) throws USBException {
        readPortStatus(port, statusData);
        return statusData.getPortStatusBits(USB_PORT_STAT_CONNECTION);
    }

    @Override
    public boolean isPortConnectedToHighSpeed(int port) throws USBException {
        readPortStatus(port, statusData);
        return statusData.getPortStatusBits(USB_PORT_STAT_HIGH_SPEED);
    }

    @Override
    public boolean isPortConnectedToLowSpeed(int port) throws USBException {
        readPortStatus(port, statusData);
        return statusData.getPortStatusBits(USB_PORT_STAT_LOW_SPEED);
    }

    @Override
    public boolean isPortConnectionStatusChanged(int port) throws USBException {
        readPortStatus(port, statusData);
        return statusData.getPortChangeBits(USB_PORT_STAT_C_CONNECTION);
    }

    @Override
    public boolean isPortEnabled(int port) throws USBException {
        readPortStatus(port, statusData);
        return statusData.getPortStatusBits(USB_PORT_STAT_ENABLE);
    }

    /** Reset the port and wait until the hub has finished it; the reset enables the port. */
    @Override
    public void resetPort(int port) throws USBException {
        testPort(port);
        setPortFeature(port, USB_PORT_FEAT_RESET);
        for (int time = 0; time < RESET_TIMEOUT; time += 10) {
            hc.delay(10);
            readPortStatus(port, statusData);
            if (statusData.getPortChangeBits(USB_PORT_STAT_C_RESET)
                || !statusData.getPortStatusBits(USB_PORT_STAT_RESET)) {
                break;
            }
        }
        clearPortFeature(port, USB_PORT_FEAT_C_RESET);
        // The device needs 10 ms after the reset (reset recovery)
        hc.delay(10);
    }

    @Override
    public void setDevice(USBDevice dev, int port) {
        testPort(port);
        this.devices[port] = dev;
    }

    @Override
    public void setPortEnabled(int port, boolean enabled) throws USBException {
        testPort(port);
        // Only the reset enables a port
        if (!enabled) {
            clearPortFeature(port, USB_PORT_FEAT_ENABLE);
        }
    }

    @Override
    public void unsetDevice(int port) {
        testPort(port);
        devices[port] = null;
    }

    private void testPort(int port) throws IllegalArgumentException {
        if ((port < 0) || (port >= nrPorts)) {
            throw new IllegalArgumentException("Invalid port number " + port);
        }
    }

    private void clearPortFeature(int port, int featureSelector) throws USBException {
        statusPort = -1;
        dev.clearFeature(USB_RT_PORT, port + 1, featureSelector);
    }

    private void setPortFeature(int port, int featureSelector) throws USBException {
        statusPort = -1;
        dev.setFeature(USB_RT_PORT, port + 1, featureSelector);
    }

    private void powerOn() throws USBException {
        for (int port = 0; port < nrPorts; port++) {
            setPortFeature(port, USB_PORT_FEAT_POWER);
        }
        // Power on to power good, and some more for the devices to connect
        hc.delay(descr.getPowerOn2PowerGood() + 100);
    }

    private void readPortStatus(int port, PortStatus data) throws USBException {
        testPort(port);
        final int now = clock.getTimeInMillis();
        if (port == statusPort && now - statusTime < STATUS_VALID) {
            return;
        }
        statusPort = -1;
        final USBControlPipe pipe = dev.getDefaultControlPipe();
        USBRequest req = statusRequests[port];
        if (req == null) {
            req = pipe.createRequest(new SetupPacket(USB_DIR_IN | USB_RT_PORT, USB_REQ_GET_STATUS, 0, port + 1, 4),
                statusData);
            statusRequests[port] = req;
        }
        pipe.syncSubmit(req, GET_TIMEOUT);
        statusPort = port;
        statusTime = now;
    }
}
