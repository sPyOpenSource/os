package org.jnode.driver.bus.usb;

import jx.timer.TimerHandler;
import jx.timer.TimerManager;
import jx.zero.AtomicVariable;
import jx.zero.CPUManager;
import jx.zero.Clock;
import jx.zero.InitialNaming;
import jx.zero.Naming;

import org.jnode.driver.bus.usb.ehci.EHCIHandoff;

/**
 * Looks for changes at the ports of all controllers, some times per second. A UHCI controller has no
 * interrupt for them.
 */
public final class USBHotplugMonitor implements Runnable, TimerHandler {

    private static final int INTERVAL = 250;

    private static final Object WAITING = new Object();
    private static final Object SIGNAL = new Object();

    private final TimerManager timerManager;
    private final CPUManager cpuManager;
    private final Clock clock;
    private final AtomicVariable wakeup;
    private USBHubMonitor[] monitors = new USBHubMonitor[0];
    /** The monitor of the system, for the monitors of hubs that are plugged in later */
    private static USBHotplugMonitor current;

    /**
     * @param timerManager
     */
    public USBHotplugMonitor(TimerManager timerManager) {
        final Naming naming = InitialNaming.getInitialNaming();
        this.timerManager = timerManager;
        this.cpuManager = (CPUManager) naming.lookup("CPUManager");
        this.clock = (Clock) naming.lookup("Clock");
        this.wakeup = cpuManager.getAtomicVariable();
        this.wakeup.set(SIGNAL);
        this.wakeup.activateListMode();
        current = this;
    }

    /** Add the monitor of a hub that has been plugged in */
    public static void register(USBHubMonitor monitor) {
        final USBHotplugMonitor hotplug = current;
        if (hotplug != null) {
            hotplug.add(monitor);
        }
    }

    /** Remove the monitor of a hub that is gone */
    public static void unregister(USBHubMonitor monitor) {
        final USBHotplugMonitor hotplug = current;
        if (hotplug != null) {
            hotplug.remove(monitor);
        }
    }

    public void remove(USBHubMonitor monitor) {
        final USBHubMonitor[] old = monitors;
        for (int i = 0; i < old.length; i++) {
            if (old[i] == monitor) {
                final USBHubMonitor[] less = new USBHubMonitor[old.length - 1];
                System.arraycopy(old, 0, less, 0, i);
                System.arraycopy(old, i + 1, less, i, old.length - i - 1);
                monitors = less;
                return;
            }
        }
    }

    /**
     * Add a controller, before the start.
     *
     * @param monitor a monitor that has been started
     */
    public void add(USBHubMonitor monitor) {
        final USBHubMonitor[] more = new USBHubMonitor[monitors.length + 1];
        System.arraycopy(monitors, 0, more, 0, monitors.length);
        more[monitors.length] = monitor;
        monitors = more;
    }

    public void start() {
        if (monitors.length > 0) {
            new Thread(this, "USB-Hotplug").start();
        }
    }

    /** Called by the thread of the timer manager. */
    @Override
    public void timer(Object arg) {
        wakeup.atomicUpdateUnblock(SIGNAL, null);
    }

    @Override
    public void run() {
        final int firstTick = timerManager.getCurrentTime();
        boolean timer = false;
        while (true) {
            EHCIHandoff.keepPortsWithCompanions();
            for (USBHubMonitor monitor : monitors) {
                monitor.pollPorts();
            }
            if (!timer && timerManager.getCurrentTime() != firstTick) {
                timerManager.addMillisIntervalTimer(INTERVAL, INTERVAL, this, null);
                timer = true;
            }
            if (timer) {
                wakeup.set(WAITING);
                wakeup.blockIfEqual(WAITING);
            } else {
                waitWithClock();
            }
        }
    }

    /** Until it is sure that the interrupts of the timer arrive. This needs the CPU all the time. */
    private void waitWithClock() {
        final int start = clock.getTimeInMillis();
        while (clock.getTimeInMillis() - start < INTERVAL) {
            cpuManager.yield();
        }
    }
}
