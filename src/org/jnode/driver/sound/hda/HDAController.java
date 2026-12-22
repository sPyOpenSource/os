package org.jnode.driver.sound.hda;

import jx.devices.pci.PCIDevice;
import jx.sound.PCMDevice;
import jx.zero.AtomicVariable;
import jx.zero.Clock;
import jx.zero.Debug;
import jx.zero.DeviceMemory;
import jx.zero.FirstLevelIrqHandler;
import jx.zero.InitialNaming;
import jx.zero.Memory;
import jx.zero.MemoryManager;
import jx.zero.timer.SleepManager;

import org.jnode.driver.sound.SharedInterrupt;
import org.jnode.util.NumberUtils;

/**
 * Intel High Definition Audio controller (specification 1.0a): commands to the codecs through
 * CORB and RIRB, and one output stream of 16-bit stereo samples.
 *
 * The registers have 8, 16 and 32 bits; the offsets below are in bytes, as in the specification.
 */
public final class HDAController implements PCMDevice, FirstLevelIrqHandler {

    private static final int GCAP = 0x00;
    private static final int GCTL = 0x08;
    private static final int WAKEEN = 0x0C;
    private static final int STATESTS = 0x0E;
    private static final int INTCTL = 0x20;
    private static final int INTSTS = 0x24;
    private static final int CORBLBASE = 0x40;
    private static final int CORBUBASE = 0x44;
    private static final int CORBWP = 0x48;
    private static final int CORBRP = 0x4A;
    private static final int CORBCTL = 0x4C;
    private static final int CORBSIZE = 0x4E;
    private static final int RIRBLBASE = 0x50;
    private static final int RIRBUBASE = 0x54;
    private static final int RIRBWP = 0x58;
    private static final int RINTCNT = 0x5A;
    private static final int RIRBCTL = 0x5C;
    private static final int RIRBSTS = 0x5D;
    private static final int RIRBSIZE = 0x5E;
    private static final int ICOI = 0x60;
    private static final int ICII = 0x64;
    private static final int ICIS = 0x68;
    private static final int DPLBASE = 0x70;
    private static final int DPUBASE = 0x74;
    private static final int STREAMS = 0x80;

    // of a stream, from the start of its registers
    private static final int SD_SIZE = 0x20;
    private static final int SD_CTL = 0x00;
    private static final int SD_STS = 0x03;
    private static final int SD_LPIB = 0x04;
    private static final int SD_CBL = 0x08;
    private static final int SD_LVI = 0x0C;
    private static final int SD_FMT = 0x12;
    private static final int SD_BDPL = 0x18;
    private static final int SD_BDPU = 0x1C;

    private static final int GCTL_RESET = 0x01;
    private static final int DMA_RUN = 0x02;
    private static final int RIRB_INTERRUPT = 0x01;
    private static final int POINTER_RESET = 0x8000;
    private static final int RIRB_EVENTS = 0x05;
    private static final int IC_BUSY = 0x01;
    private static final int IC_VALID = 0x02;
    private static final int SD_RESET = 0x01;
    private static final int SD_RUN = 0x02;
    private static final int SD_INTERRUPTS = 0x1C;
    private static final int INT_GLOBAL = 0x80000000;

    // PCI configuration
    private static final int COMMAND_MEMORY = 0x002;
    private static final int COMMAND_MASTER = 0x004;
    private static final int COMMAND_NO_INTERRUPT = 0x400;
    /** Traffic class select of the Intel controllers, in the lowest three bits */
    private static final int REG_TCSEL = 0x44 >> 2;
    private static final int REG_CAPABILITIES = 0x34 >> 2;
    private static final int STATUS_CAPABILITIES = 1 << 20;
    private static final int CAP_POWER = 0x01;
    private static final int CAP_EXPRESS = 0x10;
    private static final int DEVCTL_NO_SNOOP = 1 << 11;

    private static final int FRAGMENTS = 32;
    private static final int FRAGMENT_SIZE = 8192;
    private static final int BUFFER_SIZE = FRAGMENTS * FRAGMENT_SIZE;
    static final int STREAM_TAG = 1;
    private static final int MAX_CODECS = 15;
    private static final int COMMAND_TIMEOUT = 50;

    private final SleepManager sleepManager;
    private final Clock clock;
    private final DeviceMemory regs;
    private final String name;
    private final boolean interrupts;
    /** Set at the end of init(): before, the handler has nothing to do */
    private volatile boolean active;
    /** Offset of the registers of the output stream */
    private int sd;
    private int sdBit;

    private final Memory corb;
    private final Memory rirb;
    private int corbSize;
    private int rirbSize;
    private int rirbRead;
    /** One command after the other through registers: if the DMA for them does not work */
    private boolean immediate;

    private final Memory descriptors;
    private final Memory buffer;
    private HDACodec codec;
    private int format;

    private AtomicVariable wakeup;
    private Object wakeupValue;
    private volatile int interruptCount;
    /** The fragment that the interrupt handler clears next */
    private volatile int cleared;

    /** Prepare the PCI device; nothing here waits. */
    public HDAController(PCIDevice device, SleepManager sleepManager) {
        this.sleepManager = sleepManager;
        this.clock = (Clock) InitialNaming.getInitialNaming().lookup("Clock");
        final int bar = device.getBaseAddress(0);
        if ((bar & 0xFFFFFFF0) == 0 || (bar & 1) != 0) {
            throw new RuntimeException("HDA: no memory address");
        }
        if ((bar & 6) == 4 && device.getBaseAddress(1) != 0) {
            throw new RuntimeException("HDA: the registers are above 4 GB");
        }
        setUpIntel(device);
        device.setCommand((short) (device.getCommand() & ~COMMAND_NO_INTERRUPT
            | COMMAND_MEMORY | COMMAND_MASTER));
        final MemoryManager memoryManager =
            (MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager");
        regs = memoryManager.allocDeviceMemory(bar & 0xFFFFFFF0, 0x4000);
        if (regs.get32(0) == 0xFFFFFFFF) {
            throw new RuntimeException("HDA: the controller does not answer");
        }
        name = "Intel HD Audio " + NumberUtils.hex(device.getDeviceID() & 0xFFFF, 4);
        // The BIOS can have left it running
        regs.set32(INTCTL >> 2, 0);

        corb = allocate(memoryManager, 256 * 4);
        rirb = allocate(memoryManager, 256 * 8);
        descriptors = allocate(memoryManager, FRAGMENTS * 16);
        buffer = allocate(memoryManager, BUFFER_SIZE);
        for (int i = 0; i < FRAGMENTS; i++) {
            descriptors.set32(4 * i, buffer.getStartAddress() + i * FRAGMENT_SIZE);
            descriptors.set32(4 * i + 2, FRAGMENT_SIZE);
            descriptors.set32(4 * i + 3, 1); // interrupt on completion
        }
        interrupts = SharedInterrupt.install(device, this);
    }

    /** The memory of the system is mapped 1:1, so the start address is also the physical one. */
    private static Memory allocate(MemoryManager memoryManager, int size) {
        final Memory mem = memoryManager.allocAligned(size, 128);
        mem.fill32(0, 0, size >> 2);
        return mem;
    }

    /** What the Intel controllers want in the PCI configuration */
    private static void setUpIntel(PCIDevice device) {
        if ((device.readConfig(1) & STATUS_CAPABILITIES) != 0) {
            int cap = device.readConfig(REG_CAPABILITIES) & 0xFC;
            for (int i = 0; i < 48 && cap != 0; i++) {
                final int header = device.readConfig(cap >> 2);
                if ((header & 0xFF) == CAP_POWER) {
                    // Fully on
                    device.writeConfig((cap >> 2) + 1, device.readConfig((cap >> 2) + 1) & 0x7FFC);
                } else if ((header & 0xFF) == CAP_EXPRESS) {
                    // The DMA has to see what is still in the cache. The upper half is status bits,
                    // cleared by writing a one
                    device.writeConfig((cap >> 2) + 2,
                        device.readConfig((cap >> 2) + 2) & 0xFFFF & ~DEVCTL_NO_SNOOP);
                }
                cap = header >> 8 & 0xFC;
            }
        }
        // Traffic class 0, otherwise there can be noise
        device.writeConfig(REG_TCSEL, device.readConfig(REG_TCSEL) & ~7);
    }

    // ---------------------------------------------------------------- start

    /**
     * Reset the controller and look for a codec with a loudspeaker or a connector.
     */
    public void init() {
        reset();
        final int gcap = regs.get16(GCAP >> 1) & 0xFFFF;
        final int inputs = gcap >> 8 & 0xF;
        final int outputs = gcap >> 12 & 0xF;
        if (outputs == 0) {
            throw new RuntimeException("HDA: no output stream");
        }
        sd = STREAMS + inputs * SD_SIZE;
        sdBit = 1 << inputs;
        final int codecs = regs.get16(STATESTS >> 1) & (1 << MAX_CODECS) - 1;
        startCommands();

        for (int address = 0; address < MAX_CODECS && codec == null; address++) {
            if ((codecs & 1 << address) != 0) {
                final HDACodec found = new HDACodec(this, address);
                if (found.init()) {
                    codec = found;
                }
            }
        }
        if (codec == null) {
            throw new RuntimeException("HDA: no codec with an analog output (codec mask 0x"
                + Integer.toHexString(codecs) + ")");
        }
        active = true;
        if (interrupts) {
            regs.set32(INTCTL >> 2, INT_GLOBAL | sdBit);
        }
    }

    private void reset() {
        regs.set8(CORBCTL, (byte) 0);
        regs.set8(RIRBCTL, (byte) 0);
        regs.set32(GCTL >> 2, 0);
        if (!waitFor32(GCTL, GCTL_RESET, 0)) {
            throw new RuntimeException("HDA: reset not started");
        }
        sleepManager.mdelay(2);
        regs.set32(GCTL >> 2, GCTL_RESET);
        if (!waitFor32(GCTL, GCTL_RESET, GCTL_RESET)) {
            throw new RuntimeException("HDA: reset not finished");
        }
        // The codecs report themselves within 521 microseconds
        sleepManager.mdelay(3);
        regs.set16(WAKEEN >> 1, (short) 0);
        regs.set32(INTCTL >> 2, 0);
        regs.set32(DPLBASE >> 2, 0);
        regs.set32(DPUBASE >> 2, 0);
    }

    private void startCommands() {
        corbSize = chooseSize(CORBSIZE);
        rirbSize = chooseSize(RIRBSIZE);
        regs.set32(CORBLBASE >> 2, corb.getStartAddress());
        regs.set32(CORBUBASE >> 2, 0);
        regs.set32(RIRBLBASE >> 2, rirb.getStartAddress());
        regs.set32(RIRBUBASE >> 2, 0);
        regs.set16(CORBWP >> 1, (short) 0);
        // Not every controller shows the reset bit, so only a try
        regs.set16(CORBRP >> 1, (short) POINTER_RESET);
        waitFor16(CORBRP, POINTER_RESET, POINTER_RESET, 2);
        regs.set16(CORBRP >> 1, (short) 0);
        waitFor16(CORBRP, POINTER_RESET, 0, 2);
        regs.set16(RIRBWP >> 1, (short) POINTER_RESET);
        regs.set16(RINTCNT >> 1, (short) 1);
        rirbRead = 0;
        regs.set8(CORBCTL, (byte) DMA_RUN);
        // With its interrupt bit, which some controllers need to go on after RINTCNT answers; it does
        // not reach the processor, because INTCTL does not let it through
        regs.set8(RIRBCTL, (byte) (DMA_RUN | RIRB_INTERRUPT));
    }

    /** Take the largest number of entries that the controller offers. */
    private int chooseSize(int reg) {
        final int offered = regs.get8(reg) >> 4 & 7;
        final int choice = (offered & 4) != 0 ? 2 : (offered & 2) != 0 ? 1 : 0;
        regs.set8(reg, (byte) choice);
        return choice == 2 ? 256 : choice == 1 ? 16 : 2;
    }

    // ---------------------------------------------------------------- commands

    /**
     * Send a command to a codec and wait for the answer.
     *
     * @param command node, verb and parameter: the lowest 28 bits
     * @return the answer, 0 if there is none
     */
    int command(int address, int command) {
        final int whole = address << 28 | command;
        if (!immediate) {
            final int start = regs.get16(RIRBWP >> 1) & 0xFF;
            final int next = ((regs.get16(CORBWP >> 1) & 0xFF) + 1) % corbSize;
            rirbRead = start;
            corb.set32(next, whole);
            regs.set16(CORBWP >> 1, (short) next);
            final int time = clock.getTimeInMillis();
            while (clock.getTimeInMillis() - time < COMMAND_TIMEOUT) {
                while (rirbRead != (regs.get16(RIRBWP >> 1) & 0xFF)) {
                    rirbRead = (rirbRead + 1) % rirbSize;
                    final int answer = rirb.get32(2 * rirbRead);
                    final int source = rirb.get32(2 * rirbRead + 1);
                    // The controller stops after RINTCNT answers until this is cleared
                    regs.set8(RIRBSTS, (byte) RIRB_EVENTS);
                    if ((source & 0x1F) == address) { // bit 4: not an answer but an event
                        return answer;
                    }
                }
            }
            Debug.out.println("HDA: no answer through the ring buffer, using the registers");
            immediate = true;
            regs.set8(CORBCTL, (byte) 0);
            regs.set8(RIRBCTL, (byte) 0);
        }
        if (!waitFor16(ICIS, IC_BUSY, 0, COMMAND_TIMEOUT)) {
            return 0;
        }
        regs.set16(ICIS >> 1, (short) IC_VALID);
        regs.set32(ICOI >> 2, whole);
        regs.set16(ICIS >> 1, (short) IC_BUSY);
        return waitFor16(ICIS, IC_BUSY | IC_VALID, IC_VALID, COMMAND_TIMEOUT)
            ? regs.get32(ICII >> 2) : 0;
    }

    void delay(int millis) {
        sleepManager.mdelay(millis);
    }

    private boolean waitFor32(int reg, int mask, int value) {
        final int start = clock.getTimeInMillis();
        do {
            if ((regs.get32(reg >> 2) & mask) == value) {
                return true;
            }
        } while (clock.getTimeInMillis() - start < 100);
        return false;
    }

    private boolean waitFor16(int reg, int mask, int value, int millis) {
        final int start = clock.getTimeInMillis();
        do {
            if ((regs.get16(reg >> 1) & mask) == value) {
                return true;
            }
        } while (clock.getTimeInMillis() - start <= millis);
        return false;
    }

    private boolean waitForStream(int mask, int value) {
        final int start = clock.getTimeInMillis();
        do {
            if ((regs.get8(sd + SD_CTL) & mask) == value) {
                return true;
            }
        } while (clock.getTimeInMillis() - start <= 20);
        return false;
    }

    // ---------------------------------------------------------------- PCMDevice

    @Override
    public String getName() {
        return codec == null ? name : name + " (" + codec.getName() + ")";
    }

    @Override
    public boolean supportsRate(int rate) {
        return HDAFormat.of(rate) >= 0 && codec.supportsRate(rate);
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
        format = HDAFormat.of(rate);
        stop();
        cleared = 0;
        regs.set8(sd + SD_CTL, (byte) SD_RESET);
        waitForStream(SD_RESET, SD_RESET);
        regs.set8(sd + SD_CTL, (byte) 0);
        if (!waitForStream(SD_RESET, 0)) {
            throw new RuntimeException("HDA: the stream does not leave the reset");
        }
        regs.set8(sd + SD_STS, (byte) SD_INTERRUPTS);
        regs.set8(sd + SD_CTL + 2, (byte) (STREAM_TAG << 4));
        regs.set32(sd + SD_CBL >> 2, BUFFER_SIZE);
        regs.set16(sd + SD_LVI >> 1, (short) (FRAGMENTS - 1));
        regs.set16(sd + SD_FMT >> 1, (short) format);
        regs.set32(sd + SD_BDPL >> 2, descriptors.getStartAddress());
        regs.set32(sd + SD_BDPU >> 2, 0);
        codec.setFormat(format);
    }

    @Override
    public void start() {
        regs.set8(sd + SD_CTL, (byte) (interrupts ? SD_RUN | SD_INTERRUPTS : SD_RUN));
    }

    @Override
    public void stop() {
        regs.set8(sd + SD_CTL, (byte) 0);
        waitForStream(SD_RUN, 0);
        regs.set8(sd + SD_STS, (byte) SD_INTERRUPTS);
    }

    @Override
    public int getPosition() {
        final int position = regs.get32(sd + SD_LPIB >> 2);
        return position >= 0 && position < BUFFER_SIZE ? position : 0;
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
        codec.updateHeadphones();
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
        if (!active || (regs.get32(INTSTS >> 2) & sdBit) == 0) {
            return; // of another device at the same line
        }
        regs.set8(sd + SD_STS, (byte) SD_INTERRUPTS);
        clearPlayed();
        interruptCount++;
        if (wakeup != null) {
            wakeup.atomicUpdateUnblock(wakeupValue, null);
        }
    }
}
