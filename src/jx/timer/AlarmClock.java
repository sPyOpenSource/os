package jx.timer;

import jx.zero.Portal;

/**
 * Lets one thread of another domain wait without using the processor. Registered
 * in the naming service as {@link #PORTAL_NAME}, for the clock in the task bar.
 */
public interface AlarmClock extends Portal {

    /** The name of the portal in the naming service */
    String PORTAL_NAME = "AlarmClock";

    /** The same for the renewal of the web server's certificate */
    String CERTBOT_NAME = "AlarmClockCertbot";

    /** Returns after this time, at least a second. For one caller: a second one would wait for the first. */
    void sleep(int millis);
}
