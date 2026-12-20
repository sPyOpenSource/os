package org.jnode.driver.bus.usb.ehci;

import org.jnode.driver.bus.usb.SetupPacket;
import org.jnode.driver.bus.usb.USBException;
import org.jnode.driver.bus.usb.USBPacket;
import org.jnode.driver.bus.usb.spi.AbstractUSBControlRequest;

/**
 * Setup stage, data stage in qTDs of up to 16 KB, status stage. After a short packet in the data
 * stage the controller goes on with the status stage.
 */
final class EHCIControlRequest extends AbstractUSBControlRequest implements EHCIRequest {

    private QTD[] tds = new QTD[0];
    private int count;

    EHCIControlRequest(SetupPacket setupPacket, USBPacket dataPacket) {
        super(setupPacket, dataPacket);
    }

    @Override
    public QTD prepare(EHCIPipe pipe) throws USBException {
        final SetupPacket setup = getSetupPacket();
        final USBPacket data = getDataPacket();
        final int length = (data != null) ? setup.getLength() : 0;
        final int maxPacketSize = pipe.getMaxPacketSize();
        if (maxPacketSize <= 0) {
            throw new USBException("Invalid maximum packet size " + maxPacketSize);
        }
        final int dataTDs = (length + QTD.MAX_LENGTH - 1) / QTD.MAX_LENGTH;
        count = dataTDs + 2;
        tds = EHCIPipe.ensure(tds, count, pipe);
        final QTD status = tds[count - 1];

        // Status stage: the other direction, or IN without data; always DATA1
        status.setNext(null);
        status.setAltNext(null);
        final boolean statusIn = setup.isDirOut() || length == 0;
        status.set(statusIn ? QTD.PID_IN : QTD.PID_OUT, true, null, 0, 0, true);

        final int pid = setup.isDirIn() ? QTD.PID_IN : QTD.PID_OUT;
        boolean data1 = true;
        int offset = 0;
        for (int i = 1; i <= dataTDs; i++) {
            final int chunk = Math.min(length - offset, QTD.MAX_LENGTH);
            final QTD td = tds[i];
            td.setNext(tds[i + 1]);
            td.setAltNext(status);
            td.set(pid, data1, data.getData(), data.getOffset() + offset, chunk, false);
            if ((((chunk + maxPacketSize - 1) / maxPacketSize) & 1) != 0) {
                data1 = !data1;
            }
            offset += chunk;
        }

        final QTD setupTD = tds[0];
        setupTD.setNext(tds[1]);
        setupTD.setAltNext(null);
        setupTD.set(QTD.PID_SETUP, false, setup.getData(), setup.getOffset(), setup.getSize(), false);
        return setupTD;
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
        return index > 0 && index < count - 1;
    }

    @Override
    public String toString() {
        return "setup[" + getSetupPacket() + ']';
    }
}
