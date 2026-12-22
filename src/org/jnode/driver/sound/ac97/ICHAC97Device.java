package org.jnode.driver.sound.ac97;

import jx.devices.pci.PCIDevice;
import jx.sound.PCMDevice;
import jx.zero.AtomicVariable;
import jx.zero.Clock;
import jx.zero.FirstLevelIrqHandler;
import jx.zero.InitialNaming;
import jx.zero.Memory;
import jx.zero.MemoryManager;
import jx.zero.Ports;
import jx.zero.timer.SleepManager;

import org.jnode.driver.sound.SharedInterrupt;
import org.jnode.util.NumberUtils;

/** AC'97 controller of the Intel chipsets before HD Audio: ICH (82801AA) to ICH7. */
public final class ICHAC97Device implements PCMDevice, FirstLevelIrqHandler {

    // registers of the codec, at the first I/O address
    private static final int RESET = 0x00;
    private static final int MASTER_VOLUME = 0x02;
    private static final int HEADPHONE_VOLUME = 0x04;
    private static final int PCM_VOLUME = 0x18;
    private static final int EXTENDED_ID = 0x28;
    private static final int EXTENDED_CONTROL = 0x2A;
    private static final int PCM_RATE = 0x2C;

    // registers of the controller, at the second one; PO is the output
    private static final int PO_BASE = 0x10;
    private static final int PO_CURRENT = 0x14;
    private static final int PO_LAST = 0x15;
    private static final int PO_STATUS = 0x16;
    private static final int PO_LEFT = 0x18;
    private static final int PO_CONTROL = 0x1B;
    private static final int GLOBAL_CONTROL = 0x2C;
    private static final int GLOBAL_STATUS = 0x30;

    private static final int CONTROL_RUN = 0x01;
    private static final int CONTROL_RESET = 0x02;
    private static final int CONTROL_INTERRUPTS = 0x18;
    private static final int STATUS_EVENTS = 0x1C;
    private static final int NO_COLD_RESET = 0x02;
    private static final int CODEC_READY = 0x100;
    private static final int VARIABLE_RATE = 0x01;
    private static final int ONLY_RATE = 48000;

    private static final int COMMAND_IO = 0x001;
    private static final int COMMAND_MASTER = 0x004;
    private static final int COMMAND_NO_INTERRUPT = 0x400;

    /** Fixed by the hardware */
    private static final int FRAGMENTS = 32;
    private static final int FRAGMENT_SIZE = 8192;
    private static final int BUFFER_SIZE = FRAGMENTS * FRAGMENT_SIZE;

    private final Ports ports;
    private final Clock clock;
    private final SleepManager sleepManager;
    private final int mixer;
    private final int base;
    private final String name;
    private final Memory descriptors;
    private final Memory buffer;
    private final boolean interrupts;
    private boolean variableRate;

    private AtomicVariable wakeup;
    private Object wakeupValue;
    private volatile int interruptCount;
    /** The fragment that the interrupt handler clears next */
    private volatile int cleared;

    public static boolean isSupported(PCIDevice device) {
        switch (device.getDeviceID() & 0xFFFF) {
            case 0x2415: // ICH
            case 0x2425: // ICH0
            case 0x2445: // ICH2
            case 0x2485: // ICH3
            case 0x24C5: // ICH4
            case 0x24D5: // ICH5
            case 0x25A6: // 6300ESB
            case 0x266E: // ICH6
            case 0x27DE: // ICH7
                return true;
            default:
                return false;
        }
    }

    /** Prepare the PCI device; nothing here waits. */
    public ICHAC97Device(PCIDevice device, SleepManager sleepManager) {
        this.sleepManager = sleepManager;
        ports = (Ports) InitialNaming.getInitialNaming().lookup("Ports");
        clock = (Clock) InitialNaming.getInitialNaming().lookup("Clock");
        mixer = device.getBaseAddress(0) & 0xFFFC;
        base = device.getBaseAddress(1) & 0xFFFC;
        if (mixer == 0 || base == 0) {
            throw new RuntimeException("AC97: no I/O addresses");
        }
        device.setCommand((short) (device.getCommand() & ~COMMAND_NO_INTERRUPT
            | COMMAND_IO | COMMAND_MASTER));
        name = "Intel AC'97 " + NumberUtils.hex(device.getDeviceID() & 0xFFFF, 4);
        final MemoryManager memoryManager =
            (MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager");
        descriptors = memoryManager.allocAligned(FRAGMENTS * 8, 128);
        buffer = memoryManager.allocAligned(BUFFER_SIZE, 128);
        for (int i = 0; i < FRAGMENTS; i++) {
            descriptors.set32(2 * i, buffer.getStartAddress() + i * FRAGMENT_SIZE);
            // The number of samples, and interrupt on completion
            descriptors.set32(2 * i + 1, 0x80000000 | FRAGMENT_SIZE / 2);
        }
        interrupts = SharedInterrupt.install(device, this);
    }

    public void init() {
        stop();
        ports.outl(base + GLOBAL_CONTROL, NO_COLD_RESET);
        final int start = clock.getTimeInMillis();
        while ((ports.inl(base + GLOBAL_STATUS) & CODEC_READY) == 0) {
            if (clock.getTimeInMillis() - start > 1000) {
                throw new RuntimeException("AC97: the codec does not answer");
            }
        }
        ports.outw(mixer + RESET, (short) 0);
        sleepManager.mdelay(2);
        ports.outw(mixer + MASTER_VOLUME, (short) 0); // 0 dB
        ports.outw(mixer + HEADPHONE_VOLUME, (short) 0);
        ports.outw(mixer + PCM_VOLUME, (short) 0x0808); // 0 dB, there is some gain below
        if ((ports.inw(mixer + EXTENDED_ID) & VARIABLE_RATE) != 0) {
            ports.outw(mixer + EXTENDED_CONTROL,
                (short) (ports.inw(mixer + EXTENDED_CONTROL) | VARIABLE_RATE));
            variableRate = true;
        }
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean supportsRate(int rate) {
        return rate == ONLY_RATE || variableRate && rate >= 8000 && rate < ONLY_RATE;
    }

    @Override
    public Memory getBuffer() {
        return buffer;
    }

    @Override
    public int getBufferSize() {
        return BUFFER_SIZE;
    }

    @Override
    public int getFragmentSize() {
        return FRAGMENT_SIZE;
    }

    @Override
    public void prepare(int rate) {
        stop();
        cleared = 0;
        ports.outb(base + PO_CONTROL, (byte) CONTROL_RESET);
        final int start = clock.getTimeInMillis();
        while ((ports.inb(base + PO_CONTROL) & CONTROL_RESET) != 0) {
            if (clock.getTimeInMillis() - start > 100) {
                throw new RuntimeException("AC97: the output does not leave the reset");
            }
        }
        if (variableRate) {
            ports.outw(mixer + PCM_RATE, (short) rate);
        }
        ports.outl(base + PO_BASE, descriptors.getStartAddress());
        ports.outb(base + PO_LAST, (byte) (FRAGMENTS - 1));
    }

    @Override
    public void start() {
        ports.outb(base + PO_CONTROL, (byte) (interrupts ? CONTROL_RUN | CONTROL_INTERRUPTS : CONTROL_RUN));
    }

    @Override
    public void stop() {
        ports.outb(base + PO_CONTROL, (byte) 0);
        ports.outw(base + PO_STATUS, (short) STATUS_EVENTS);
    }

    /** The controller stops after the last valid fragment: let that always be the one before. */
    private int keepRunning() {
        final int current = ports.inb(base + PO_CURRENT) & (FRAGMENTS - 1);
        ports.outb(base + PO_LAST, (byte) (current + FRAGMENTS - 1 & FRAGMENTS - 1));
        return current;
    }

    @Override
    public int getPosition() {
        int current = keepRunning();
        int left = ports.inw(base + PO_LEFT) & 0xFFFF;
        int again = ports.inb(base + PO_CURRENT) & (FRAGMENTS - 1);
        while (again != current) { // it went on to the next fragment in between
            current = again;
            left = ports.inw(base + PO_LEFT) & 0xFFFF;
            again = ports.inb(base + PO_CURRENT) & (FRAGMENTS - 1);
        }
        return ((current + 1) * FRAGMENT_SIZE - 2 * left) % BUFFER_SIZE;
    }

    @Override
    public void setWakeup(AtomicVariable variable, Object value) {
        wakeupValue = value;
        wakeup = variable;
    }

    @Override
    public int getInterruptCount() {
        return interruptCount;
    }

    @Override
    public void poll() {
    }

    /** Silence behind the output: otherwise old sound is repeated when no new one comes in time. */
    private void clearPlayed() {
        final int current = getPosition() / FRAGMENT_SIZE;
        while (cleared != current) {
            buffer.fill32(0, cleared * (FRAGMENT_SIZE >> 2), FRAGMENT_SIZE >> 2);
            cleared = (cleared + 1) % FRAGMENTS;
        }
    }

    /** In a special thread: it must not wait, allocate or throw. */
    @Override
    public void interrupt() {
        final int status = ports.inw(base + PO_STATUS) & STATUS_EVENTS;
        if (status == 0) {
            return; // of another device at the same line
        }
        ports.outw(base + PO_STATUS, (short) status);
        clearPlayed(); // getPosition() keeps the output running
        interruptCount++;
        if (wakeup != null) {
            wakeup.atomicUpdateUnblock(wakeupValue, null);
        }
    }
}
