package org.jnode.driver.bus.usb.ehci;

import java.util.Vector;

import jx.zero.MemoryManager;

import org.jnode.driver.bus.usb.USBConstants;
import org.jnode.driver.bus.usb.USBDevice;
import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBException;
import org.jnode.driver.bus.usb.USBPipe;
import org.jnode.driver.bus.usb.USBPipeListener;
import org.jnode.driver.bus.usb.USBRequest;
import org.jnode.driver.bus.usb.spi.AbstractUSBRequest;
import org.jnode.util.NumberUtils;

/**
 * One endpoint of a device: a queue head in the asynchronous schedule (control, bulk) or in the
 * periodic schedule (interrupt), which executes one request after the other.
 */
class EHCIPipe implements USBPipe, USBConstants {

    private static final int SPEED_FULL = 0;
    private static final int SPEED_LOW = 1;
    private static final int SPEED_HIGH = 2;

    /** NAK counter reload for high-speed asynchronous endpoints, as Linux uses */
    private static final int NAK_RELOAD = 4;
    /** Interrupt endpoints: start in microframe 0 of each frame */
    private static final int SMASK = 0x01;
    /** Complete splits of a full- or low-speed interrupt transfer in microframes 2, 3 and 4 */
    private static final int CMASK_SPLIT = 0x1C;

    private final EHCICore core;
    private final MemoryManager rm;
    private final int transferType;
    final USBDevice device;
    private final USBEndPoint endPoint;
    private final int endPointNum;
    private final int maxPktSize;
    private final QH qh;
    /** Where a transfer goes after a short packet: a qTD that is never active */
    private final QTD stop;
    private final Vector queue = new Vector();
    private final Vector listeners = new Vector();
    private EHCIRequest activeRequest;
    private boolean open;
    /**
     * The qTDs of the pipe, for one request after the other: the kernel gives every memory
     * object a block of 1 KB, and only some thousand of them, so they are not made per request
     */
    private QTD[] pool = new QTD[0];

    EHCIPipe(EHCICore core, MemoryManager rm, USBDevice device, USBEndPoint ep, int transferType) {
        this.core = core;
        this.rm = rm;
        this.device = device;
        this.endPoint = ep;
        this.transferType = transferType;
        this.endPointNum = (ep != null) ? ep.getDescriptor().getEndPointNumber() : 0;
        this.maxPktSize = (ep != null) ? ep.getDescriptor().getMaxPacketSize() : -1;
        this.qh = new QH(rm);
        this.stop = new QTD(rm);
    }

    /** Grow an array of qTDs to at least count entries, keeping the ones there are. */
    static QTD[] ensure(QTD[] tds, int count, EHCIPipe pipe) {
        if (tds.length >= count) {
            return tds;
        }
        final QTD[] more = new QTD[count];
        System.arraycopy(tds, 0, more, 0, tds.length);
        for (int i = tds.length; i < count; i++) {
            more[i] = new QTD(pipe.rm);
        }
        return more;
    }

    /** The qTDs for the request that is going to run */
    final QTD[] qtds(int count) {
        pool = ensure(pool, count, this);
        return pool;
    }

    final QTD stopTD() {
        return stop;
    }

    final USBEndPoint getEndPoint() {
        return endPoint;
    }

    /** The maximum packet size, without the high-bandwidth bits */
    final int getMaxPacketSize() {
        final int size = (maxPktSize > 0) ? maxPktSize : device.getMaxPacketSize(endPointNum);
        return size & 0x7FF;
    }

    final QH queueHead() {
        return qh;
    }

    @Override
    public final boolean isControlPipe() {
        return transferType == USB_ENDPOINT_XFER_CONTROL;
    }

    @Override
    public final boolean isInterruptPipe() {
        return transferType == USB_ENDPOINT_XFER_INT;
    }

    @Override
    public final boolean isIsochronousPipe() {
        return transferType == USB_ENDPOINT_XFER_ISOC;
    }

    @Override
    public final boolean isBulkPipe() {
        return transferType == USB_ENDPOINT_XFER_BULK;
    }

    @Override
    public final boolean isOpen() {
        return open;
    }

    @Override
    public void open() throws USBException {
        if (isIsochronousPipe()) {
            throw new USBException("EHCI: isochronous transfers are not supported");
        }
        core.disableInterrupts();
        try {
            if (open) {
                return;
            }
            setEndpoint();
            qh.clear();
            core.addPipe(this);
            core.link(qh, isInterruptPipe());
            open = true;
        } finally {
            core.enableInterrupts();
        }
    }

    @Override
    public void close() {
        core.disableInterrupts();
        try {
            if (!open) {
                return;
            }
            open = false;
            core.removePipe(this);
        } finally {
            core.enableInterrupts();
        }
        // Waits until the controller does not use the queue head any more
        core.unlink(qh, isInterruptPipe());
        core.disableInterrupts();
        try {
            if (activeRequest != null) {
                deactivate(activeRequest);
                cancel(activeRequest);
                activeRequest = null;
            }
            while (!queue.isEmpty()) {
                final USBRequest req = (USBRequest) queue.elementAt(0);
                queue.removeElementAt(0);
                cancel(req);
            }
        } finally {
            core.enableInterrupts();
        }
    }

    private static void cancel(USBRequest request) {
        final AbstractUSBRequest req = (AbstractUSBRequest) request;
        req.setStatus(USBREQ_ST_TIMEOUT);
        req.setCompleted(true);
    }

    @Override
    public void asyncSubmit(USBRequest request) throws USBException {
        if (!open) {
            throw new USBException("Not open");
        }
        if (!(request instanceof EHCIRequest)) {
            throw new IllegalArgumentException("Invalid request type (EHCIRequest)");
        }
        final AbstractUSBRequest usbReq = (AbstractUSBRequest) request;
        usbReq.setCompleted(false);
        usbReq.setActualLength(0);
        usbReq.setStatus(0);
        // No interrupts off here, as in the UHCI driver: listeners submit from the interrupt
        // handler, which must not turn them on again
        if (activeRequest == null) {
            activate((EHCIRequest) request);
        } else {
            queue.addElement(request);
        }
    }

    @Override
    public void syncSubmit(USBRequest request, int timeout) throws USBException {
        asyncSubmit(request);
        if (!open) {
            abort((EHCIRequest) request);
            throw new USBException("Not open");
        }
        core.waitFor(request, timeout);
        if (!request.isCompleted()) {
            abort((EHCIRequest) request);
            throw new USBException("Timeout on request");
        }
        final int status = request.getStatus();
        if ((status & USBREQ_ST_ERROR_MASK) != 0) {
            throw new USBException("USB error 0x" + NumberUtils.hex(status));
        }
    }

    /** Takes a request that did not finish in time away from the controller */
    private void abort(EHCIRequest request) {
        if (activeRequest == request) {
            // The controller may work on the queue head right now: take it out of the schedule
            core.unlink(qh, isInterruptPipe());
            core.disableInterrupts();
            try {
                if (activeRequest == request) {
                    deactivate(request);
                    activeRequest = null;
                }
                qh.clear();
                if (open) {
                    core.link(qh, isInterruptPipe());
                    startNext();
                }
            } finally {
                core.enableInterrupts();
            }
        } else {
            core.disableInterrupts();
            queue.removeElement(request);
            core.enableInterrupts();
        }
    }

    private static void deactivate(EHCIRequest request) {
        final QTD[] tds = request.tds();
        for (int i = 0; i < request.count(); i++) {
            tds[i].deactivate();
        }
    }

    @Override
    public void addListener(USBPipeListener listener) {
        listeners.addElement(listener);
    }

    @Override
    public void removeListener(USBPipeListener listener) {
        listeners.removeElement(listener);
    }

    /** From the interrupt handler, or from a poll with interrupts off */
    final void handleInterrupt() {
        if (!open) {
            return;
        }
        EHCIRequest finished = null;
        final EHCIRequest req = activeRequest;
        if (req != null && checkCompleted(req)) {
            activeRequest = null;
            finished = req;
            // An interrupt pipe goes on at once. After an error the driver decides: an endpoint
            // that is halted, or a device that is gone, would fail forever.
            if (isInterruptPipe() && (req.getStatus() & USBREQ_ST_ERROR_MASK) == 0) {
                firePipeEvent(req);
                finished = null;
                try {
                    asyncSubmit(req);
                } catch (USBException ex) {
                    // closed
                }
            }
        }
        startNext();
        // Last, because a listener may submit the same request again
        if (finished != null) {
            firePipeEvent(finished);
        }
    }

    private void startNext() {
        if (activeRequest == null && !queue.isEmpty()) {
            final EHCIRequest next = (EHCIRequest) queue.elementAt(0);
            queue.removeElementAt(0);
            try {
                activate(next);
            } catch (USBException ex) {
                final AbstractUSBRequest areq = (AbstractUSBRequest) next;
                areq.setStatus(USBREQ_ST_BITSTUFF);
                areq.setCompleted(true);
            }
        }
    }

    private void activate(EHCIRequest req) throws USBException {
        final QTD first = req.prepare(this);
        activeRequest = req;
        // The address and the packet size of endpoint 0 change while a device is set up
        setEndpoint();
        qh.start(first);
    }

    /**
     * Has the request finished? Then set its status and length, and the data toggle of the
     * endpoint.
     */
    private boolean checkCompleted(EHCIRequest req) {
        final QTD[] tds = req.tds();
        final int count = req.count();
        int actual = 0;
        int status = 0;
        int lastToken = 0;
        boolean executed = false;
        int i = 0;
        while (i < count) {
            final int token = tds[i].token();
            if (QTD.isActive(token)) {
                return false;
            }
            lastToken = token;
            executed = true;
            if (QTD.isHalted(token)) {
                status = errorStatus(token);
                break;
            }
            final int done = tds[i].length() - QTD.remaining(token);
            if (req.isDataStage(i)) {
                actual += done;
                if (done < tds[i].length()) {
                    // A short packet: a control transfer goes on with its status stage
                    if (isControlPipe() && i < count - 1) {
                        i = count - 1;
                        continue;
                    }
                    break;
                }
            }
            i++;
        }
        if (status == 0) {
            status = USBREQ_ST_COMPLETED;
        }
        if (endPoint != null && !isControlPipe() && executed) {
            // The controller writes back the toggle of the next packet
            final boolean data0 = !QTD.isData1(lastToken);
            if (endPoint.getDataToggle() != data0) {
                endPoint.toggle();
            }
        }
        final AbstractUSBRequest usbReq = (AbstractUSBRequest) req;
        usbReq.setStatus(status);
        usbReq.setActualLength(actual);
        usbReq.setCompleted(true);
        return true;
    }

    private static int errorStatus(int token) {
        int status = 0;
        if ((token & QTD.TOKEN_BUFFER_ERROR) != 0) {
            status |= USBREQ_ST_DATABUFFER;
        }
        if ((token & QTD.TOKEN_BABBLE) != 0) {
            status |= USBREQ_ST_BABBLE;
        }
        if ((token & (QTD.TOKEN_XACT_ERROR | QTD.TOKEN_MISSED_MICROFRAME)) != 0) {
            status |= USBREQ_ST_TIMEOUT;
        }
        if (status == 0) {
            // halted without an error: the endpoint answered with STALL
            status = USBREQ_ST_STALLED;
        }
        return status;
    }

    private void firePipeEvent(EHCIRequest request) {
        final boolean error = (request.getStatus() & USBREQ_ST_ERROR_MASK) != 0;
        final int max = listeners.size();
        for (int i = 0; i < max; i++) {
            final USBPipeListener l = (USBPipeListener) listeners.elementAt(i);
            if (error) {
                l.requestFailed(request);
            } else {
                l.requestCompleted(request);
            }
        }
    }

    /**
     * The endpoint characteristics and capabilities of the queue head (EHCI 1.0, 3.6.2). A full-
     * or low-speed device behind a high-speed hub gets split transactions through the
     * transaction translator of that hub.
     */
    private void setEndpoint() {
        final int speed = device.isHighSpeed() ? SPEED_HIGH : (device.isLowSpeed() ? SPEED_LOW : SPEED_FULL);
        final int rawSize = (maxPktSize > 0) ? maxPktSize : device.getMaxPacketSize(endPointNum);
        int characteristics = (device.getUSBDeviceId() & 0x7F) | ((endPointNum & 0xF) << 8) | (speed << 12)
            | QH.DTC | ((rawSize & 0x7FF) << 16);
        if (isControlPipe() && speed != SPEED_HIGH) {
            characteristics |= 1 << 27;
        }
        if (!isInterruptPipe() && speed == SPEED_HIGH) {
            characteristics |= NAK_RELOAD << 28;
        }
        int mult = 1;
        if (isInterruptPipe() && speed == SPEED_HIGH) {
            mult += (rawSize >> 11) & 3;
        }
        int capabilities = mult << 30;
        if (speed != SPEED_HIGH) {
            // The nearest high-speed hub upstream does the split transactions
            USBDevice dev = device;
            USBDevice hub = dev.getParentDevice();
            while (hub != null && !hub.isHighSpeed()) {
                dev = hub;
                hub = dev.getParentDevice();
            }
            if (hub != null) {
                capabilities |= ((hub.getUSBDeviceId() & 0x7F) << 16) | (((dev.getParentPort() + 1) & 0x7F) << 23);
            }
        }
        if (isInterruptPipe()) {
            capabilities |= SMASK;
            if (speed != SPEED_HIGH) {
                capabilities |= CMASK_SPLIT << 8;
            }
        }
        qh.setEndpoint(characteristics, capabilities);
    }
}
