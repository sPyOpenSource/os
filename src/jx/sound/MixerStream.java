package jx.sound;

import jx.zero.CPUState;
import jx.zero.Memory;
import jx.zero.Service;

/**
 * A stream of the {@link SoundMixer}: a ring buffer that the client fills and the thread of the
 * mixer empties. The two counters are each written by one side only, so no lock is needed.
 */
final class MixerStream implements SoundStream, Service {

    /** Bytes, a power of two: 1.4 seconds of 48 kHz stereo */
    static final int BUFFER_SIZE = 256 * 1024;
    /** Start with so many milliseconds in the buffer */
    private static final int PREFILL_MILLIS = 300;
    /** Wake the client when so many bytes are free */
    private static final int REFILL = BUFFER_SIZE / 4;
    private static final int FULL_GAIN = 256;
    /** Bits of the fraction between two samples when the rate is converted */
    private static final int FRACTION_BITS = 13;

    private final SoundMixer mixer;
    private final Memory buffer;
    final int rate;
    final int channels;
    private final int frameSize;
    private final int prefill;

    /** Bytes written and read since the start, modulo 2^32 */
    private volatile int written;
    private volatile int read;
    private volatile boolean finishing;
    private volatile boolean closed;
    private volatile int gain = FULL_GAIN;
    private volatile boolean muted;
    private volatile CPUState waiting;
    private int underruns;

    // Only for the thread of the mixer:
    private boolean playing;
    /** The client was too slow, but maybe nobody has heard it yet */
    private boolean starved;
    /** Position between two samples, in units of 1 / rate of the device */
    private int phase;
    /** Bytes in the buffer of the device until the last sample of this stream is heard */
    int pending;
    /** Samples of this stream have been put into the buffer of the device */
    boolean started;

    MixerStream(SoundMixer mixer, Memory buffer, int rate, int channels) {
        this.mixer = mixer;
        this.buffer = buffer;
        this.rate = rate;
        this.channels = channels;
        this.frameSize = channels * 2;
        this.prefill = Math.min(rate / 1000 * PREFILL_MILLIS * frameSize, BUFFER_SIZE / 2);
    }

    // ---------------------------------------------------------------- the client

    @Override
    public int write(Memory samples, int offset, int length) {
        if (closed || finishing) {
            return -1;
        }
        final int position = written;
        int count = Math.min(length, BUFFER_SIZE - (position - read));
        count -= count % frameSize;
        if (count <= 0) {
            return 0;
        }
        final int start = position & (BUFFER_SIZE - 1);
        final int first = Math.min(count, BUFFER_SIZE - start);
        buffer.copyFromMemory(samples, offset, start, first);
        if (first < count) {
            buffer.copyFromMemory(samples, offset + first, 0, count - first);
        }
        written = position + count;
        mixer.wake();
        return count;
    }

    @Override
    public void notifyWhenFree(CPUState thread) {
        waiting = thread;
        mixer.wake();
    }

    @Override
    public void finish() {
        finishing = true;
        mixer.wake();
    }

    @Override
    public void stop() {
        closed = true;
        mixer.wake();
    }

    @Override
    public boolean isOpen() {
        return !closed;
    }

    @Override
    public void setVolume(int percent) {
        gain = SoundMixer.toGain(percent);
    }

    @Override
    public void setMute(boolean mute) {
        muted = mute;
    }

    @Override
    public int getUnderruns() {
        return underruns;
    }

    // ---------------------------------------------------------------- the thread of the mixer

    Memory getBuffer() {
        return buffer;
    }

    void close() {
        closed = true;
    }

    /** @return the thread to unblock now, or null */
    CPUState takeWaiting() {
        final CPUState thread = waiting;
        if (thread == null || !closed && (finishing || BUFFER_SIZE - (written - read) < REFILL)) {
            return null;
        }
        waiting = null;
        return thread;
    }

    /** Has everything been put into the buffer of the device? */
    boolean isDrained() {
        return finishing && written - read < frameSize;
    }

    /** Is there something to play now? */
    boolean isReady() {
        if (closed) {
            return false;
        }
        final int available = written - read;
        if (available < frameSize) {
            starved |= playing && !finishing;
            playing = false;
            return false;
        }
        if (!playing) {
            playing = finishing || available >= prefill;
        }
        if (playing) {
            starved = false;
        }
        return playing;
    }

    /** The device has played so many bytes */
    void advance(int bytes) {
        pending = Math.max(0, pending - bytes);
        if (pending == 0 && starved) {
            starved = false;
            if (!finishing) {
                underruns++;
            }
        }
    }

    private int getGain() {
        return muted ? 0 : gain;
    }

    /** Can the samples go to the device as they are? */
    boolean isPlain(int deviceRate) {
        return channels == 2 && rate == deviceRate && gain == FULL_GAIN && !muted;
    }

    /** Copy up to length bytes. @return the number of bytes copied */
    int copyTo(Memory target, int offset, int length) {
        started = true;
        final int position = read;
        int count = Math.min(length, written - position);
        count -= count % frameSize;
        final int start = position & (BUFFER_SIZE - 1);
        final int first = Math.min(count, BUFFER_SIZE - start);
        target.copyFromMemory(buffer, start, offset, first);
        if (first < count) {
            target.copyFromMemory(buffer, 0, offset + first, count - first);
        }
        read = position + count;
        return count;
    }

    /**
     * Add samples to those of the other streams, left and right alternating.
     *
     * @return the number of frames added
     */
    int mixTo(int[] sum, int frames, int deviceRate) {
        started = true;
        final int g = getGain();
        final int size = frameSize;
        final int right = channels == 2 ? 1 : 0;
        final int end = written;
        int position = read;
        int done = 0;
        if (rate == deviceRate) {
            while (done < frames && end - position >= size) {
                final int i = (position & (BUFFER_SIZE - 1)) >> 1;
                sum[2 * done] += sample(i) * g >> 8;
                sum[2 * done + 1] += sample(i + right) * g >> 8;
                position += size;
                done++;
            }
        } else {
            while (done < frames && end - position >= size) {
                final int i = (position & (BUFFER_SIZE - 1)) >> 1;
                // Between the last sample and nothing yet: hold the last one
                final int j = end - position >= 2 * size
                    ? ((position + size) & (BUFFER_SIZE - 1)) >> 1 : i;
                final int fraction = (phase << FRACTION_BITS) / deviceRate;
                sum[2 * done] += between(sample(i), sample(j), fraction) * g >> 8;
                sum[2 * done + 1] += between(sample(i + right), sample(j + right), fraction) * g >> 8;
                done++;
                phase += rate;
                while (phase >= deviceRate) {
                    phase -= deviceRate;
                    position += size;
                }
            }
            if (end - position < 0) {
                position = end; // more than one frame per step
            }
        }
        read = position;
        return done;
    }

    private static int between(int a, int b, int fraction) {
        return a + ((b - a) * fraction >> FRACTION_BITS);
    }

    /** With the sign, which get16 does not promise */
    private int sample(int index) {
        return buffer.get16(index) << 16 >> 16;
    }
}
