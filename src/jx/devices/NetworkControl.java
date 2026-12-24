package jx.devices;

import jx.zero.Portal;

/**
 * Shows the state of the network and joins wireless networks. There are two portals with this
 * interface in the naming service, because a portal serves one caller after the other and
 * {@link #waitForStatus} takes its time.
 */
public interface NetworkControl extends Portal {

    /** For the commands */
    String PORTAL_NAME = "NetworkControl";
    /** For one thread that waits for changes */
    String STATUS_NAME = "NetworkStatus";

    /** Some lines of text for the user */
    String getStatus();

    /**
     * Waits until the status is another one, or the list of networks is new.
     *
     * @param last the text that the caller has, or null
     * @return the new status
     */
    String waitForStatus(String last);

    /** Is there a wireless card that can be used? */
    boolean hasWiFi();

    /** Looks for wireless networks. This takes some seconds. */
    void scan();

    /**
     * The wireless networks of the last scan, the strongest first. Each has a line: the signal in
     * dBm, a tab, why it cannot be used (empty if it can), a tab, the name. Each character of the
     * name is one byte of it.
     */
    String getNetworks();

    /**
     * Joins a wireless network and leaves the present one.
     *
     * @param save write the name and the password to the USB stick once the network is joined
     * @return what is wrong with the name or the password, or null
     */
    String connect(String name, String password, boolean save);

    /** Leaves the wireless network, until the next connect or restart */
    void disconnect();
}
