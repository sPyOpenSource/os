package jx.sound;

import jx.zero.CPUState;
import jx.zero.Memory;
import jx.zero.Portal;

/**
 * One output of the sound service. Only one thread may write to it. No method blocks;
 * {@link SoundOutput} is a wrapper whose write method waits.
 */
public interface SoundStream extends Portal {

    /**
     * Append samples.
     *
     * Playing starts when some time is buffered, so that it does not stutter, or with
     * {@link #finish()}.
     *
     * @param samples signed 16-bit samples, little endian
     * @param offset the first byte in samples
     * @param length the number of bytes
     * @return the number of bytes taken, only whole frames: 0 if the buffer is full, -1 if the
     *         stream is closed
     */
    int write(Memory samples, int offset, int length);

    /**
     * Unblock a thread, once, when a good part of the buffer is free, or when the stream is closed.
     * SoundOutput shows how to wait with it.
     */
    void notifyWhenFree(CPUState thread);

    /** No more samples will come: play what is buffered and close. */
    void finish();

    /** Stop now, forget what is buffered and close. */
    void stop();

    /** Is there still something to hear, or can samples still be written? */
    boolean isOpen();

    /** @param percent the volume of this stream, from 0 to 100 */
    void setVolume(int percent);

    void setMute(boolean mute);

    /** How often the samples came too late */
    int getUnderruns();
}
