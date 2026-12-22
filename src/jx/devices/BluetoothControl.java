package jx.devices;

import jx.zero.Portal;

/**
 * Pairs Bluetooth mice. There are two portals with this interface in the naming service, because a
 * portal serves one caller after the other and {@link #waitForStatus} takes its time.
 */
public interface BluetoothControl extends Portal {

    /** For the commands */
    String PORTAL_NAME = "Bluetooth";
    /** For one thread that waits for changes */
    String STATUS_NAME = "BluetoothStatus";

    /** Looks for a mouse in pairing mode for 90 seconds, and pairs it */
    void startPairing();

    void cancelPairing();

    /** Removes all paired mice and their keys */
    void forgetAll();

    /** Some lines of text for the user */
    String getStatus();

    /**
     * Waits until the status is another one.
     *
     * @param last the text that the caller has, or null
     * @return the new status
     */
    String waitForStatus(String last);
}
