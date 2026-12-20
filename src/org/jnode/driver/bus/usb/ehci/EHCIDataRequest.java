package org.jnode.driver.bus.usb.ehci;

import org.jnode.driver.bus.usb.USBEndPoint;
import org.jnode.driver.bus.usb.USBException;
import org.jnode.driver.bus.usb.USBPacket;
import org.jnode.driver.bus.usb.spi.AbstractUSBDataRequest;

/**
 * A bulk or interrupt transfer in qTDs of up to 16 KB. The data toggle starts with the one of
 * the endpoint; after the transfer the pipe takes the next one from the last qTD.
 */
final class EHCIDataRequest extends AbstractUSBDataRequest implements EHCIRequest {

    private QTD[] tds = new QTD[0];
    private int count;

    EHCIDataRequest(USBPacket dataPacket) {
        super(dataPacket);
    }

    @Override
    public QTD prepare(EHCIPipe pipe) throws USBException {
        final USBEndPoint ep = pipe.getEndPoint();
        final USBPacket data = getDataPacket();
        if (ep == null || data == null) {
            throw new USBException("A data request needs an endpoint and a data packet");
        }
        final int maxPacketSize = pipe.getMaxPacketSize();
        if (maxPacketSize <= 0) {
            throw new USBException("Invalid maximum packet size " + maxPacketSize);
        }
        final int length = getTransferLength();
        count = (length == 0) ? 1 : (length + QTD.MAX_LENGTH - 1) / QTD.MAX_LENGTH;
        tds = EHCIPipe.ensure(tds, count, pipe);
        final int pid = ep.getDescriptor().isDirIn() ? QTD.PID_IN : QTD.PID_OUT;
        boolean data1 = !ep.getDataToggle();
        int offset = 0;
        for (int i = 0; i < count; i++) {
            final int chunk = Math.min(length - offset, QTD.MAX_LENGTH);
            final QTD td = tds[i];
            final boolean last = (i == count - 1);
            td.setNext(last ? null : tds[i + 1]);
            // after a short packet the transfer is over
            td.setAltNext(pipe.stopTD());
            td.set(pid, data1, data.getData(), data.getOffset() + offset, chunk, last);
            final int packets = (chunk == 0) ? 1 : (chunk + maxPacketSize - 1) / maxPacketSize;
            if ((packets & 1) != 0) {
                data1 = !data1;
            }
            offset += chunk;
        }
        return tds[0];
    }

    @Override
    public QTD[] tds() {
        return tds;
    }

    @Override
    public int count() {
        return count;
    }

    @Override
    public boolean isDataStage(int index) {
        return true;
    }
}
