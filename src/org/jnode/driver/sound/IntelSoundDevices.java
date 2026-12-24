package org.jnode.driver.sound;

import java.util.Vector;

import jx.devices.pci.PCIAccess;
import jx.devices.pci.PCIDevice;
import jx.sound.PCMDevice;
import jx.zero.Debug;
import jx.zero.timer.SleepManager;

import org.jnode.driver.sound.ac97.ICHAC97Device;
import org.jnode.driver.sound.hda.HDAController;

/**
 * Finds the sound controllers of an Intel chipset: High Definition Audio (from the ICH6 of 2004
 * on, so also the 5 series), or its predecessor AC'97.
 */
public final class IntelSoundDevices {

    private static final int VENDOR_INTEL = 0x8086;
    /** Class and subclass: multimedia, HD Audio */
    private static final int CLASS_HDA = 0x0403;
    /** Multimedia, audio device: AC'97, and HD Audio controllers with a DSP (from Skylake on) */
    private static final int CLASS_AUDIO = 0x0401;

    /** HDAController and ICHAC97Device objects */
    private final Vector controllers = new Vector();

    /**
     * Look for controllers and claim them, without waiting. Only this accesses the PCI
     * configuration, which is not safe while another thread does the same.
     * @param pci
     * @param sleepManager
     */
    public IntelSoundDevices(PCIAccess pci, SleepManager sleepManager) {
        for (int i = 0; i < pci.getNumberOfDevices(); i++) {
            final PCIDevice dev = pci.getDeviceAt(i);
            final int type = dev.getClassCode() >> 8;
            if ((dev.getVendorID() & 0xFFFF) != VENDOR_INTEL || type != CLASS_HDA && type != CLASS_AUDIO) {
                continue;
            }
            try {
                if (ICHAC97Device.isSupported(dev)) {
                    controllers.addElement(new ICHAC97Device(dev, sleepManager));
                } else {
                    controllers.addElement(new HDAController(dev, sleepManager));
                }
            } catch (Throwable t) {
                Debug.out.println("Sound: controller at " + dev.getAddress() + " not used: " + t.getMessage());
            }
        }
    }

    public boolean isEmpty() {
        return controllers.isEmpty();
    }

    /**
     * Start the first controller that has something to hear. This waits for the hardware.
     *
     * @return null if there is none
     */
    public PCMDevice init() {
        for (int i = 0; i < controllers.size(); i++) {
            final Object controller = controllers.elementAt(i);
            try {
                if (controller instanceof ICHAC97Device) {
                    ((ICHAC97Device) controller).init();
                } else {
                    ((HDAController) controller).init();
                }
                return (PCMDevice) controller;
            } catch (Throwable t) {
                Debug.out.println("Sound: controller not used: " + t.getMessage());
            }
        }
        return null;
    }
}
