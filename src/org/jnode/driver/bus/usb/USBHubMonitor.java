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
 
package org.jnode.driver.bus.usb;

import jx.devices.Device;
import jx.zero.InitialNaming;
import jx.zero.Memory;
import jx.zero.MemoryManager;
import jx.zero.timer.SleepManager;
import org.jnode.driver.bus.usb.hub.USBHubDriver;
import org.jnode.driver.bus.usb.uhci.UHCICore;
//import org.jnode.driver.DeviceAlreadyRegisteredException;
//import org.jnode.driver.DeviceManager;
//import org.jnode.driver.DriverException;
import org.jnode.util.NumberUtils;

/**
 * Class used to watch an USB HUB for changes in the connection status of its ports.
 * <p/>
 * To have the best chance of success we do things in the exact same order as Windoze98. This
 * should not be necessary, but some devices do not follow the USB specs to the letter.
 * <p/>
 * These are the events on the bus when a hub is attached:
 * <ul>
 * <li>Get device and config descriptors (see attach code)</li>
 * <li>Get hub descriptor (see above)</li>
 * <li>For all ports
 * <ul>
 * <li>turn on power</li>
 * <li>wait for power to become stable</li>
 * </ul>
 * </li>
 * <li>For all ports
 * <ul>
 * <li>clear C_PORT_CONNECTION</li>
 * </ul>
 * </li>
 * <li>For all ports
 * <ul>
 * <li>get port status</li>
 * <li>if device connected
 * <ul>
 * <li>wait 100 ms</li>
 * <li>turn on reset</li>
 * <li>wait</li>
 * <li>clear C_PORT_RESET</li>
 * <li>get port status</li>
 * <li>proceed with device attachment</li>
 * </ul>
 * </li>
 * </ul>
 * </li>
 * </ul>
 *
 * @author Ewout Prangsma (epr@users.sourceforge.net)
 */
public class USBHubMonitor implements USBConstants {

    /**
     * A listener that is notified whenever a device has been fully enumerated on the bus.
     * Implementations may attach device-specific drivers (e.g. mass storage) to the device.
     */
    public interface USBDeviceAttachListener {
        void deviceAttached(USBDevice device);

        /**
         * The device has been unplugged. Its pipes are closed after this call. This is also called
         * for devices that the listener does not use.
         */
        void deviceDetached(USBDevice device);
    }

    /**
     * My logger
     */
    //protected final Logger log = Logger.getLogger(getClass());
    /**
     * The hub device
     */
    private final Device hubDevice;
    /**
     * The Hub API
     */
    private final USBHubAPI hub;
    /**
     * The device manager
     */
    //private final DeviceManager dm;
    /**
     * The monitor thread (if started)
     */
    private USBHubMonitorThread thread;
    SleepManager sleepManager;
    /** The controller of the bus */
    private final USBHostControllerAPI api;
    /** Does this monitor look at its ports? Not the UHCI controllers that are not at I/O ports */
    private final boolean scan;
    /** The hub device, null for the root hub of a controller */
    private final USBDevice parentDevice;
    /** The monitors of the hubs at the ports of this hub */
    private USBHubMonitor[] hubMonitors;
    private int pollCount;
    /**
     * Registered device attach listeners
     */
    private USBDeviceAttachListener[] attachListeners = new USBDeviceAttachListener[0];
    /**
     * How often to try a device that has just been plugged in. The contacts can bounce.
     */
    private static final int ATTACH_ATTEMPTS = 3;

    /**
     * Initialize a new instance.
     *
     * @param hubDevice
     * @param hub
     * @param sleepManager
     */
    public USBHubMonitor(Device hubDevice, USBHostControllerAPI hub, SleepManager sleepManager) {
        this.sleepManager = sleepManager;
        this.hubDevice = hubDevice;
        if (hub == null) {
            throw new IllegalArgumentException("USBHostControllerAPI is null");
        }
        this.hub = hub.getRootHUB();
        this.api = hub;
        this.scan = !(hub instanceof UHCICore) || ((UHCICore) hub).getVersion() == 1;
        this.parentDevice = null;
        this.hubMonitors = new USBHubMonitor[this.hub.getNumPorts()];
        //this.dm = hubDevice.getManager();
    }

    /**
     * The monitor of a hub device.
     *
     * @param hub the hub
     * @param hc the controller of the bus
     * @param hubDevice the hub device
     */
    public USBHubMonitor(USBHubAPI hub, USBHostControllerAPI hc, SleepManager sleepManager, USBDevice hubDevice) {
        this.sleepManager = sleepManager;
        this.hubDevice = null;
        this.hub = hub;
        this.api = hc;
        this.scan = true;
        this.parentDevice = hubDevice;
        this.hubMonitors = new USBHubMonitor[hub.getNumPorts()];
    }

    /**
     * Do the actual monitoring.
     * @param first
     */
    protected void checkStatus(boolean first) {
        final int ports = hub.getNumPorts();
        for (int port = 0; port < ports; port++) {
            try {
                if (first && hub.isPortConnected(port)) {
                    hub.setPortEnabled(port, false);
                    sleep(100);
                    hub.resetPort(port);
                    sleep(100);
                }
                if (first || hub.isPortConnectionStatusChanged(port)) {
                    portConnectionStatusChanged(port);
                }
            } catch (USBException ex) {
                System.out.println("USB port " + port + ": " + ex.getMessage());
            }
        }
    }

    /**
     * Look for devices that have been plugged in or unplugged since the last call. Call it again
     * and again after {@link #startMonitor()}, always in the same thread.
     */
    public void pollPorts() {
        if (thread == null || !scan) {
            return; // the ports were not scanned at the start either
        }
        if (parentDevice != null && (++pollCount & 3) != 0) {
            // The ports of a hub cost USB transfers: once a second is enough
            return;
        }
        final int ports = hub.getNumPorts();
        for (int port = 0; port < ports; port++) {
            try {
                pollPort(port);
            } catch (Throwable t) {
                System.out.println("USB port " + port + ": " + t);
            }
        }
    }

    private void pollPort(int port) throws USBException {
        final boolean changed = hub.isPortConnectionStatusChanged(port);
        final boolean connected = hub.isPortConnected(port);
        final USBDevice dev = hub.getDevice(port);
        if (!changed && (connected || dev == null)) {
            return;
        }
        // First, so that a change from now on is seen the next time
        hub.clearPortConnectionStatusChanged(port);
        if (connected && dev != null) {
            // Spurious connection-status change; keep the working device.
            return;
        }
        // A device that is connected again has been reset, so it is like a new one
        if (dev != null) {
            detach(port);
        }
        if (!connected) {
            hub.setPortEnabled(port, false);
            return;
        }
        for (int i = 0; i < ATTACH_ATTEMPTS && hub.isPortConnected(port); i++) {
            try {
                attach(port);
                return;
            } catch (USBException ex) {
                System.out.println("USB port " + port + ": " + ex.getMessage());
            }
        }
        hub.setPortEnabled(port, false);
    }

    /**
     * Tell the drivers that the device of a port is gone and release everything it has used.
     */
    private void detach(int port) {
        final USBDevice dev = hub.getDevice(port);
        if (dev == null) {
            return;
        }
        System.out.println("USB device removed: " + dev.getDescriptor());
        hub.unsetDevice(port);
        final USBHubMonitor child = hubMonitors[port];
        if (child != null) {
            // First the devices at the ports of the hub
            hubMonitors[port] = null;
            USBHotplugMonitor.unregister(child);
            child.detachAll();
        }
        final USBDeviceAttachListener[] listeners = attachListeners;
        for (USBDeviceAttachListener listener : listeners) {
            try {
                listener.deviceDetached(dev);
            } catch (Throwable t) {
                System.out.println("Detach listener " + listener + " failed: " + t);
            }
        }
        api.closePipes(dev);
        dev.getUSBBus().freeDeviceID(dev.getUSBDeviceId());
    }

    /**
     * The connection status of a given port has changed.
     *
     * @param port
     * @throws org.jnode.driver.bus.usb.USBException
     */
    protected void portConnectionStatusChanged(int port) throws USBException {
        //System.out.println("USB hub connection status changed for port " + port);

        // First, so that pollPorts sees a change from now on
        hub.clearPortConnectionStatusChanged(port);
        if (hub.isPortConnected(port)) {
            attach(port);
        } else {
            detach(port);
            hub.setPortEnabled(port, false);
        }
    }

    /**
     * Enumerate the device at a port and tell the listeners about it.
     *
     * @param port
     * @throws USBException
     */
    private void attach(int port) throws USBException {
        //log.debug("Port " + port + " is connected");
        // Wait for at least 100ms to stabilize
        sleep(100);
        // Reset the port
        hub.resetPort(port);
        if (!hub.isPortConnected(port)) {
            // Gone, or given to a companion controller (a full- or low-speed device at EHCI)
            return;
        }
        // Wait a while for reset to stabilize
        sleep(100);

        final int speed;
        if (hub.isPortConnectedToLowSpeed(port)) {
            speed = USB_SPEED_LOW;
            //log.debug("Port " + port + " is connected to lowspeed device");
        } else if (hub.isPortConnectedToHighSpeed(port)) {
            //log.debug("Port " + port + " is connected to highspeed device");
            speed = USB_SPEED_HIGH;
        } else {
            //log.debug("Port " + port + " is connected to fullspeed device");
            speed = USB_SPEED_FULL;
        }

        // Create the new device
        ; // System.out.println("Creating USBDevice: " + speed);
        if (hub == null) {
            throw new USBException("hub is null in portConnectionStatusChanged");
        }
        final USBBus bus = hub.getUSBBus();
        if (bus == null) {
            throw new USBException("USBBus is null for port " + port);
        }
        final USBDevice dev = new USBDevice(bus, speed);
        dev.setParent(hub, parentDevice, port);
        final USBControlPipe pipe = dev.getDefaultControlPipe();
        if (pipe == null) {
            throw new USBException("defaultControlPipe is null for device at port " + port);
        }
        ; // System.out.println("  opening control pipe");
        pipe.open();

        // Now set the address
        ; // System.out.println("  allocating device ID");
        final int devId = dev.getUSBBus().allocDeviceID();
        try {
            // Set the device address
            ; // System.out.println("  setting address " + devId);
            dev.setAddress(devId);
            ; // System.out.println("Now using address 0x" + NumberUtils.hex(devId, 2));
            sleep(100); // Let the address settle
            //log.debug("After sleep");

            // Determine the maximum packet size by fetching 8 bytes of device descriptor.
            //log.debug("Fetching first 8 bytes of device descriptor");
            final DeviceDescriptor devDescr = new DeviceDescriptor();
            dev.readDescriptor(USB_RECIP_DEVICE, USB_DT_DEVICE, 0, 0, 8, devDescr);
            dev.setDescriptor(devDescr);
            //System.out.println("devDescr[0-7]=" + devDescr + ", len=" + devDescr.getLength());

            // Fetch the complete device descriptor.
            dev.readDescriptor(USB_RECIP_DEVICE, USB_DT_DEVICE, 0, 0, USB_DT_DEVICE_SIZE, devDescr);
            //log.debug("read devDescr=" + devDescr);
            dev.setFullDescriptor(devDescr);
            //System.out.println("Full devDescr=" + devDescr);

            // Get all configurations.
            final int confCount = devDescr.getNumConfigurations();
            ; // System.out.println("  confCount=" + confCount);
            for (int i = 0; i < confCount; i++) {
                ; // System.out.println("  reading configuration " + i);
                final USBConfiguration conf = getConfiguration(dev, i);
                if (conf == null) {
                    throw new USBException("getConfiguration returned null for conf " + i);
                }
                dev.setConfiguration(i, conf);
                //log.debug("Read configuration " + conf);
            }
            // Set configuration 0
            final USBConfiguration conf0 = dev.getConfiguration(0);
            if (conf0 == null) {
                throw new USBException("getConfiguration(0) returned null");
            }
            dev.setConfiguration(conf0);

            // Load the strings of the device descriptor
            devDescr.loadStrings(dev);
            ; // System.out.println("Got descriptor " + devDescr);

            // Register the device with the HUB
            //log.debug("hub.setDevice");
            hub.setDevice(dev, port);
            // Notify device attach listeners (e.g. mass storage drivers)
            fireDeviceAttached(dev);
            if (devDescr.getDeviceClass() == USB_CLASS_HUB) {
                startHub(dev, port);
            }
            // Register the device with the device manager
            //log.debug("dm.register");
            //dm.register(dev);

            //log.debug("Found USB device " + devDescr);
        } catch (USBException ex) {
            //log.debug("Port status 0x" + NumberUtils.hex(hub.getPortStatus(port)));
            attachFailed(dev, devId, port);
            throw ex;
        } catch (Exception ex) {
            attachFailed(dev, devId, port);
            throw new USBException(ex);
        }
    }

    private void attachFailed(USBDevice dev, int devId, int port) throws USBException {
        hub.unsetDevice(port);
        api.closePipes(dev);
        dev.getUSBBus().freeDeviceID(devId);
        // The device may still use the address 0, which the next new device needs
        hub.setPortEnabled(port, false);
    }

    /**
     * Gets a specific configuration for the given device.
     *
     * @param dev
     * @param confNum
     */
    private final USBConfiguration getConfiguration(USBDevice dev, int confNum) throws USBException {
        // First read enough to get the wTotalLength
        final ConfigurationDescriptor initDescr = new ConfigurationDescriptor();
        dev.readDescriptor(USB_RECIP_DEVICE, USB_DT_CONFIG, confNum, 0, USB_DT_CONFIG_SIZE, initDescr);
        MemoryManager rm = (MemoryManager)InitialNaming.getInitialNaming().lookup("MemoryManager");
        // Now get the full configuration data
        final int totalLength = initDescr.getTotalLength() & 0xFFFF;
        if (totalLength < USB_DT_CONFIG_SIZE) {
            throw new USBException("Invalid configuration descriptor (length " + totalLength + ")");
        }
        final Memory data = rm.alloc(totalLength);
        final USBPacket dataP = new USBPacket(data);
        dev.readDescriptor(USB_RECIP_DEVICE, USB_DT_CONFIG, confNum, 0, data.size(), dataP);

        // Get the configuration strings
        final ConfigurationDescriptor confDescr = new ConfigurationDescriptor(data, 0, USB_DT_CONFIG_SIZE);
        confDescr.loadStrings(dev);

        // Create the configuration
        final USBConfiguration conf = new USBConfiguration(dev, confDescr);

        // Parse the interface descriptors
        final int intfCount = confDescr.getNumInterfaces();
        int offset = confDescr.getLength();
        for (int i = 0; i < intfCount; i++) {
            // Skip class specific descriptors and alternate settings of the interface before
            while (dataP.getByte(offset + 1) != USB_DT_INTERFACE || dataP.getByte(offset + 3) != 0) {
                final int length = dataP.getByte(offset);
                offset += length;
                if (length == 0 || offset + USB_DT_INTERFACE_SIZE > data.size()) {
                    throw new USBException("Invalid configuration descriptor");
                }
            }
            final InterfaceDescriptor intfDescr = new InterfaceDescriptor(data, offset, USB_DT_INTERFACE_SIZE);
            intfDescr.loadStrings(dev);
            offset += intfDescr.getLength();
            final USBInterface intf = new USBInterface(conf, intfDescr);
            conf.setInterface(i, intf);

            // Parse the endpoint descriptors
            final int epCount = intfDescr.getNumEndPoints();
            for (int epIndex = 0; epIndex < epCount;) {
                final int dType = dataP.getByte(offset + 1);
                if (dType == USB_DT_ENDPOINT) {
                    // It is an e
                    final EndPointDescriptor epDescr = new EndPointDescriptor(data, offset, USB_DT_ENDPOINT_SIZE);
                    offset += epDescr.getLength();
                    final USBEndPoint ep = new USBEndPoint(intf, epDescr);
                    intf.setEndPoint(epIndex++, ep);
                } else {
                    // Skip this unknown descriptor
                    //log.debug("Skipping unknown descriptor type " + dType);
                    offset += dataP.getByte(offset); // Length
                }
            }
        }

        return conf;
    }

    /**
     * Sleep a while
     *
     * @param ms
     */
    private void sleep(int ms) {
        //try {
            api.delay(ms);
        //} catch (InterruptedException ex) {
            // Ignore
        //}
    }

    /**
     * Register a listener that is notified whenever a device has been fully
     * enumerated on this bus.
     *
     * @param listener the listener to add
     */
    /** A hub has been plugged in: look at its ports, now and from now on */
    private void startHub(USBDevice dev, int port) {
        try {
            final USBHubDriver driver = new USBHubDriver(dev, api);
            final USBHubMonitor child = new USBHubMonitor(driver, api, sleepManager, dev);
            final USBDeviceAttachListener[] listeners = attachListeners;
            for (USBDeviceAttachListener listener : listeners) {
                child.addAttachListener(listener);
            }
            System.out.println("USB hub with " + driver.getNumPorts() + " ports"
                + (dev.isHighSpeed() ? " (USB 2.0)" : ""));
            hubMonitors[port] = child;
            child.startMonitor();
            USBHotplugMonitor.register(child);
        } catch (Throwable t) {
            System.out.println("USB hub not started: " + t.getMessage());
        }
    }

    /** The hub is gone: so are the devices at its ports */
    void detachAll() {
        thread = null;
        for (int port = 0; port < hub.getNumPorts(); port++) {
            detach(port);
        }
    }

    public synchronized void addAttachListener(USBDeviceAttachListener listener) {
        final USBDeviceAttachListener[] old = attachListeners;
        final USBDeviceAttachListener[] nw = new USBDeviceAttachListener[old.length + 1];
        System.arraycopy(old, 0, nw, 0, old.length);
        nw[old.length] = listener;
        attachListeners = nw;
    }

    /**
     * Remove a previously registered device attach listener.
     *
     * @param listener the listener to remove
     */
    public synchronized void removeAttachListener(USBDeviceAttachListener listener) {
        final USBDeviceAttachListener[] old = attachListeners;
        for (int i = 0; i < old.length; i++) {
            if (old[i] == listener) {
                final USBDeviceAttachListener[] nw = new USBDeviceAttachListener[old.length - 1];
                System.arraycopy(old, 0, nw, 0, i);
                System.arraycopy(old, i + 1, nw, i, old.length - i - 1);
                attachListeners = nw;
                return;
            }
        }
    }

    /**
     * Notify all registered listeners that the given device has been enumerated.
     * Exceptions/Errors thrown by a listener are logged so that enumeration
     * cleanup continues normally.
     *
     * @param dev the fully enumerated device
     */
    private void fireDeviceAttached(USBDevice dev) {
        final USBDeviceAttachListener[] listeners = attachListeners;
        for (USBDeviceAttachListener listener : listeners) {
            try {
                listener.deviceAttached(dev);
            } catch (Throwable t) {
                System.out.println("Attach listener " + listener + " failed: " + t);
                t.printStackTrace();
            }
        }
    }

    /**
     * @see org.jnode.driver.DeviceListener#deviceStarted(org.jnode.driver.Device)
     */
    public void startMonitor() {
        if (thread == null) {
            thread = new USBHubMonitorThread("HubMonitor-"/* + hubDevice.getId()*/);
            //thread.start();
        }
        if (scan)
            thread.run();
    }

    /**
     * @see org.jnode.driver.DeviceListener#deviceStop(org.jnode.driver.Device)
     */
    public void stopMonitor() {
        final USBHubMonitorThread thread = this.thread;
        if (thread != null) {
            thread.stopThread();
            try {
                thread.join(2000);
            } catch (InterruptedException ex) {
                // Ignore
            }
        }
        this.thread = null;
    }

    /**
     * The actual monitor thread.
     *
     * @author Ewout Prangsma (epr@users.sourceforge.net)
     */
    class USBHubMonitorThread extends Thread {

        private boolean stop;
        private boolean first = true;
        
        public USBHubMonitorThread(String name) {
            super(name);
            this.stop = false;
        }

        public void stopThread() {
            this.stop = true;
        }

        @Override
        public void run() {
            //boolean first = true;
            //while (!stop) {
                try {
                    //try {
                        // a device that has just been given to this controller needs some time
                        api.delay(500);
                    //} catch (InterruptedException ex) {
                      //  stop = true;
                    //}
                    checkStatus(first);
                } catch (Exception ex) {
                    //log.error("Error in USBHubMonitor", ex);
                    System.out.println("USB ports not scanned: " + ex);
                }
                first = false;
            //}
        }

    }
}
