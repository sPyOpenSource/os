package org.jnode.driver.bus.usb.ehci;

import org.jnode.driver.bus.usb.USBException;
import org.jnode.driver.bus.usb.USBRequest;

/**
 * A request that an EHCI pipe can execute: a chain of qTDs, made once and used again for every
 * submission, because the memory for them is never given back.
 */
interface EHCIRequest extends USBRequest {

    /** Fill in the qTDs for a new submission; @return the first */
    QTD prepare(EHCIPipe pipe) throws USBException;

    /** The qTDs of the current submission */
    QTD[] tds();

    int count();

    /** Does the qTD carry data (not the setup or status stage of a control transfer)? */
    boolean isDataStage(int index);
}
