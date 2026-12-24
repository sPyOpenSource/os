package jx.sound;

import jx.zero.CPUManager;
import jx.zero.InitialNaming;
import jx.zero.Memory;

/** Writes to a stream of the sound service and waits while its buffer is full. */
public final class SoundOutput {

    private final SoundStream stream;
    private final CPUManager cpuManager =
        (CPUManager) InitialNaming.getInitialNaming().lookup("CPUManager");

    /** @return an output, or null if the sound service cannot open one */
    public static SoundOutput open(SoundSystem sound, int sampleRate, int channels) {
        final SoundStream stream = sound.open(sampleRate, channels);
        return stream == null ? null : new SoundOutput(stream);
    }

    public SoundOutput(SoundStream stream) {
        this.stream = stream;
    }

    public SoundStream getStream() {
        return stream;
    }

    /** @return false if the stream has been closed */
    public boolean write(Memory samples, int offset, int length) {
        int done = 0;
        while (done < length) {
            final int n = stream.write(samples, offset + done, length - done);
            if (n < 0) {
                return false;
            }
            done += n;
            if (n == 0) {
                pause();
            }
        }
        return true;
    }

    /** Play what has been written, and wait until it has been heard. */
    public void finish() {
        stream.finish();
        while (stream.isOpen()) {
            pause();
        }
    }

    /** Can return early */
    private void pause() {
        // An unblock that comes before the block is remembered
        cpuManager.clearUnblockFlag();
        stream.notifyWhenFree(cpuManager.getCPUState());
        cpuManager.blockIfNotUnblocked();
    }
}
