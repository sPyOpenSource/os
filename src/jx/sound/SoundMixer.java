package jx.sound;

import jx.fs.FS;
import jx.timer.TimerHandler;
import jx.timer.TimerManager;
import jx.zero.AtomicVariable;
import jx.zero.BootFS;
import jx.zero.CPUManager;
import jx.zero.CPUState;
import jx.zero.Clock;
import jx.zero.Debug;
import jx.zero.IRQ;
import jx.zero.InitialNaming;
import jx.zero.Memory;
import jx.zero.MemoryManager;
import jx.zero.Naming;
import jx.zero.ReadOnlyMemory;
import jx.zero.Service;

/**
 * The sound service: mixes the open streams into the ring buffer of the device.
 *
 * Its thread sleeps while nothing plays. While something plays, the interrupts of the device wake
 * it up; if they do not arrive (another driver can have the interrupt line for itself), the timer
 * does, four times a second, and the thread fills the buffer for a longer time.
 *
 * Without interrupts, sound can be repeated while this thread gets no processor time for more than
 * a second.
 *
 * To register it in the naming service, a subclass outside of jdk0.jll is needed, see AI.SoundService.
 */
public class SoundMixer implements SoundSystem, Service, Runnable {

    private static final int MAX_STREAMS = 8;
    private static final int FRAME_SIZE = 4;
    private static final int CHUNK_FRAMES = 1024;
    private static final int CHUNK = CHUNK_FRAMES * FRAME_SIZE;
    private static final int TIMER_MILLIS = 250;
    /**
     * Buffer so many milliseconds in the device at first: also the delay of a volume change. It
     * becomes more when this thread has to wait long for the processor.
     */
    private static final int LEAD_MILLIS = 400;
    private static final int DEFAULT_RATE = 48000;
    private static final int POLL_STEPS = 16;
    /** In the boot image, in the order of the constants in SoundSystem. test/WM/src/SoundPack.java makes them. */
    private static final String[] SYSTEM_SOUND_FILES = {"javaos_startup.wav", "javaos_shutdown.wav",
        "javaos_click.wav", "javaos_error.wav", "javaos_notify.wav"};

    private final PCMDevice device;
    private final Memory ring;
    private final int ringSize;
    private final CPUManager cpuManager;
    private final TimerManager timerManager;
    private final MemoryManager memoryManager;
    private final IRQ irq;
    private final Clock clock;
    private final AtomicVariable wakeup;
    private final Object waiting = new Object();
    private final Object signal = new Object();

    private final MixerStream[] streams = new MixerStream[MAX_STREAMS];
    private final MixerStream[] ready = new MixerStream[MAX_STREAMS];
    private int readyCount;
    /** Buffers of closed streams for new ones */
    private final Memory[] freeBuffers = new Memory[MAX_STREAMS];
    private final int[] sum = new int[CHUNK_FRAMES * 2];

    private final SoundClip[] clips = new SoundClip[SYSTEM_SOUNDS];

    private int volume = 100;
    private volatile int gain = 256;
    private volatile boolean muted;

    /** Writes a clip that is longer than the buffer of a stream */
    private static final class ClipWriter implements Runnable {
        private final SoundStream stream;
        private final SoundClip clip;
        private final int written;

        ClipWriter(SoundStream stream, SoundClip clip, int written) {
            this.stream = stream;
            this.clip = clip;
            this.written = written;
        }

        @Override
        public void run() {
            final SoundOutput output = new SoundOutput(stream);
            if (output.write(clip.samples, clip.offset + written, clip.length - written)) {
                output.finish();
            }
        }
    }

    /** An object of its own, because a service can have only one portal interface */
    private final class Tick implements TimerHandler {
        @Override
        public void timer(Object arg) {
            if (running) {
                wake();
            }
        }
    }

    // The state of the device, only for the thread:
    private volatile boolean running;
    private boolean polling;
    private int rate;
    /** The position of the device at the last look */
    private int position;
    /** Where the next samples go */
    private int writePosition;
    /** Bytes between the two */
    private int queued;
    /** Bytes of silence since the last sound */
    private int silence;
    private int lead;
    /** The lead in milliseconds that has turned out to be necessary */
    private int leadMillis = LEAD_MILLIS;
    /** How often the device had nothing to play in the middle of a stream */
    private int gaps;
    private int lastInterrupts;
    private int bytesWithoutInterrupt;
    private int lastLook;
    private int steps;

    public SoundMixer(PCMDevice device, TimerManager timerManager) {
        final Naming naming = InitialNaming.getInitialNaming();
        this.device = device;
        this.timerManager = timerManager;
        this.ring = device.getBuffer();
        this.ringSize = device.getBufferSize();
        this.cpuManager = (CPUManager) naming.lookup("CPUManager");
        this.memoryManager = (MemoryManager) naming.lookup("MemoryManager");
        this.irq = (IRQ) naming.lookup("IRQ");
        this.clock = (Clock) naming.lookup("Clock");
        this.wakeup = cpuManager.getAtomicVariable();
        this.wakeup.set(signal);
        this.wakeup.activateListMode();
        device.setWakeup(wakeup, signal);
    }

    public void start() {
        loadSystemSounds();
        new Thread(this, "SoundMixer").start();
    }

    private void loadSystemSounds() {
        final BootFS bootFS = (BootFS) InitialNaming.getInitialNaming().lookup("BootFS");
        for (int i = 0; i < SYSTEM_SOUNDS; i++) {
            final String name = SYSTEM_SOUND_FILES[i];
            try {
                if (bootFS.lookup(name)) {
                    // The kernel gives read-only memory, which is of another type
                    final ReadOnlyMemory file = bootFS.getFile(name);
                    final Memory image = memoryManager.alloc(file.size());
                    file.copyToMemory(image, 0, 0, file.size());
                    clips[i] = new WavPlayer(this, image, name).toClip();
                } else {
                    Debug.out.println("Sound: no " + name + " in the boot image");
                }
            } catch (Throwable t) {
                Debug.out.println("Sound: " + name + ": " + t.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- SoundSystem

    @Override
    public String getDeviceName() {
        return device.getName();
    }

    @Override
    public SoundStream open(int sampleRate, int channels) {
        if (sampleRate < 8000 || sampleRate > 192000 || channels < 1 || channels > 2) {
            return null;
        }
        Memory buffer = null;
        irq.disableAll();
        for (int i = 0; i < MAX_STREAMS && buffer == null; i++) {
            buffer = freeBuffers[i];
            freeBuffers[i] = null;
        }
        irq.enableAll();
        if (buffer == null) {
            buffer = memoryManager.alloc(MixerStream.BUFFER_SIZE);
        }
        final MixerStream stream = new MixerStream(this, buffer, sampleRate, channels);
        boolean added = false;
        irq.disableAll();
        for (int i = 0; i < MAX_STREAMS && !added; i++) {
            if (streams[i] == null) {
                streams[i] = stream;
                added = true;
            }
        }
        irq.enableAll();
        return added ? stream : null;
    }

    @Override
    public boolean play(String fileName) {
        final FS fs = (FS) InitialNaming.getInitialNaming().lookup(WavPlayer.FS_PORTAL);
        if (fs == null) {
            return false;
        }
        boolean free = false;
        for (int i = 0; i < MAX_STREAMS; i++) {
            free |= streams[i] == null;
        }
        if (free) {
            new Thread(new WavPlayer(this, fs, fileName), "WavPlayer").start();
        }
        return free;
    }

    @Override
    public boolean playSystemSound(int which) {
        final SoundClip clip = which < 0 || which >= SYSTEM_SOUNDS ? null : clips[which];
        final SoundStream stream = clip == null ? null : open(clip.rate, clip.channels);
        if (stream == null) {
            return false;
        }
        final int written = stream.write(clip.samples, clip.offset, clip.length);
        if (written == clip.length) {
            stream.finish();
        } else {
            new Thread(new ClipWriter(stream, clip, written), "SystemSound").start();
        }
        return true;
    }

    @Override
    public boolean isPlaying() {
        for (int i = 0; i < MAX_STREAMS; i++) {
            if (streams[i] != null) {
                return true;
            }
        }
        // The end of the last sound can still be on the way through the device
        return running;
    }

    @Override
    public void setVolume(int percent) {
        volume = Math.max(0, Math.min(100, percent));
        gain = toGain(volume);
    }

    @Override
    public int getVolume() {
        return volume;
    }

    @Override
    public void setMute(boolean mute) {
        muted = mute;
    }

    @Override
    public boolean isMuted() {
        return muted;
    }

    /** The ear hears ratios: the square of the percentage is a good approximation. 256 is 1. */
    static int toGain(int percent) {
        final int p = Math.max(0, Math.min(100, percent));
        return p * p * 256 / 10000;
    }

    // ---------------------------------------------------------------- the thread

    /** There can be something to do */
    void wake() {
        wakeup.atomicUpdateUnblock(signal, null);
    }

    @Override
    public void run() {
        final int firstTick = timerManager.getCurrentTime();
        boolean timer = false;
        while (true) {
            // First this, then the work: what happens meanwhile is not lost
            wakeup.set(waiting);
            try {
                step();
            } catch (Throwable t) {
                Debug.out.println("Sound: " + t + ", stopping the output");
                abort();
            }
            unblockClients();
            // Early in the boot the timer interrupt does not run yet
            if (!timer && timerManager.getCurrentTime() != firstTick) {
                timerManager.addMillisIntervalTimer(TIMER_MILLIS, TIMER_MILLIS, new Tick(), null);
                timer = true;
            }
            if (timer || !running) {
                wakeup.blockIfEqual(waiting);
            } else {
                for (int i = 0; i < 20; i++) {
                    cpuManager.yield();
                }
            }
        }
    }

    private void abort() {
        device.stop();
        running = false;
        for (int i = 0; i < MAX_STREAMS; i++) {
            final MixerStream stream = streams[i];
            if (stream != null) {
                stream.close();
            }
        }
        removeClosed();
    }

    private void step() {
        removeClosed();
        findReady();
        if (running) {
            advance();
        } else if (readyCount > 0) {
            begin(ready[0].rate);
        }
        if (!running) {
            finishSilent();
            return;
        }
        while (readyCount > 0 && lead - queued >= CHUNK) {
            mix();
            findReady();
        }
        if (silence > 2 * device.getFragmentSize()) {
            device.stop();
            running = false;
            finishSilent();
            return;
        }
        if (++steps >= POLL_STEPS) {
            steps = 0;
            device.poll();
        }
    }

    private void begin(int wanted) {
        rate = device.supportsRate(wanted) ? wanted : DEFAULT_RATE;
        ring.clear();
        device.prepare(rate);
        position = 0;
        writePosition = 0;
        queued = 0;
        silence = 0;
        setLead();
        lastInterrupts = device.getInterruptCount();
        bytesWithoutInterrupt = 0;
        lastLook = clock.getTimeInMillis();
        steps = 0;
        while (readyCount > 0 && lead - queued >= CHUNK) {
            mix();
            findReady();
        }
        device.start();
        running = true;
    }

    private void setLead() {
        // Never the whole ring buffer: the device must not catch up with itself
        final int most = ringSize - 2 * device.getFragmentSize();
        lead = polling ? most : Math.min(most, rate / 1000 * leadMillis * FRAME_SIZE);
        lead -= lead % CHUNK;
    }

    /** What has the device played since the last look? */
    private void advance() {
        final int now = device.getPosition() & -FRAME_SIZE;
        final int silenceBefore = silence;
        int played = now - position;
        if (played < 0) {
            played += ringSize;
        }
        // Silence behind the device; the interrupt handler does the same, if it is called
        final int first = Math.min(played, ringSize - position);
        ring.fill32(0, position >> 2, first >> 2);
        ring.fill32(0, 0, (played - first) >> 2);
        position = now;
        if (isLapped()) {
            played = Math.max(played, queued);
        }
        queued -= played;
        silence = 0;
        if (queued <= 0) {
            // The end of the last sound can still be on the way through the device
            silence = silenceBefore - queued;
            queued = 0;
        }
        for (int i = 0; i < MAX_STREAMS; i++) {
            final MixerStream stream = streams[i];
            if (stream != null) {
                stream.advance(played);
                if (stream.isDrained() && stream.pending == 0) {
                    stream.close();
                }
            }
        }
        // A new stream may well come when little or nothing is left of the others: that is not late
        boolean late = false;
        for (int i = 0; i < readyCount; i++) {
            late |= ready[i].started;
        }
        if (late && queued < lead / 3 && lead < ringSize - 2 * device.getFragmentSize() - CHUNK) {
            leadMillis *= 2;
            setLead();
        }
        if (queued == 0 && readyCount > 0) {
            // Too late: go on a little before the device
            writePosition = (position + CHUNK) % ringSize;
            queued = CHUNK;
            silence = 0;
            if (late) {
                gaps++;
                Debug.out.println("Sound: a gap, number " + gaps + ", now " + leadMillis + " ms ahead");
            }
        }
        watchInterrupts(played);
    }

    /** Has the device gone through the whole ring buffer since the last look? */
    private boolean isLapped() {
        final int last = lastLook;
        lastLook = clock.getTimeInMillis();
        return polling ? (lastLook - last) / 4 * (rate / 1000) >= ringSize / FRAME_SIZE / 4
            : device.getInterruptCount() - lastInterrupts >= ringSize / device.getFragmentSize();
    }

    private void watchInterrupts(int played) {
        final int interrupts = device.getInterruptCount();
        if (interrupts != lastInterrupts) {
            lastInterrupts = interrupts;
            bytesWithoutInterrupt = 0;
            return;
        }
        bytesWithoutInterrupt += played;
        if (!polling && bytesWithoutInterrupt > 4 * device.getFragmentSize()) {
            Debug.out.println("Sound: no interrupts, using the timer instead");
            polling = true;
            setLead();
        }
    }

    private void findReady() {
        readyCount = 0;
        for (int i = 0; i < MAX_STREAMS; i++) {
            final MixerStream stream = streams[i];
            if (stream != null && stream.isReady()) {
                ready[readyCount++] = stream;
            }
        }
    }

    /** Streams that were finished without a sample to play */
    private void finishSilent() {
        for (int i = 0; i < MAX_STREAMS; i++) {
            final MixerStream stream = streams[i];
            if (stream != null && stream.isDrained()) {
                stream.close();
            }
        }
        removeClosed();
    }

    private void removeClosed() {
        for (int i = 0; i < MAX_STREAMS; i++) {
            final MixerStream stream = streams[i];
            if (stream != null && !stream.isOpen()) {
                irq.disableAll();
                streams[i] = null;
                freeBuffers[i] = stream.getBuffer();
                irq.enableAll();
                unblock(stream);
            }
        }
    }

    private void unblockClients() {
        for (int i = 0; i < MAX_STREAMS; i++) {
            final MixerStream stream = streams[i];
            if (stream != null) {
                unblock(stream);
            }
        }
    }

    private void unblock(MixerStream stream) {
        final CPUState thread = stream.takeWaiting();
        if (thread != null) {
            cpuManager.unblock(thread);
        }
    }

    /** Fill the next CHUNK bytes from the ready streams, or fewer at the end of the last stream */
    private void mix() {
        final int space = Math.min(CHUNK, ringSize - writePosition);
        int bytes;
        if (readyCount == 1 && ready[0].isPlain(rate) && gain == 256 && !muted) {
            bytes = ready[0].copyTo(ring, writePosition, space);
            ready[0].pending = queued + bytes;
        } else {
            final int frames = space / FRAME_SIZE;
            for (int i = 0; i < 2 * frames; i++) {
                sum[i] = 0;
            }
            int most = 0;
            for (int i = 0; i < readyCount; i++) {
                final int count = ready[i].mixTo(sum, frames, rate);
                ready[i].pending = queued + count * FRAME_SIZE;
                most = Math.max(most, count);
            }
            final int g = muted ? 0 : gain;
            final int start = writePosition >> 2;
            for (int i = 0; i < most; i++) {
                ring.set32(start + i, (limit(sum[2 * i + 1] * g >> 8) << 16)
                    | (limit(sum[2 * i] * g >> 8) & 0xFFFF));
            }
            bytes = most * FRAME_SIZE;
        }
        writePosition = (writePosition + bytes) % ringSize;
        queued += bytes;
    }

    private static int limit(int value) {
        return value > 32767 ? 32767 : value < -32768 ? -32768 : value;
    }
}
