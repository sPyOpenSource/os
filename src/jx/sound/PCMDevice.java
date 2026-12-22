package jx.sound;

import jx.zero.AtomicVariable;
import jx.zero.Memory;

/**
 * What a sound card driver offers to the sound service: one output of 16-bit stereo samples from
 * a ring buffer that the device reads again and again.
 */
public interface PCMDevice {

    String getName();

    boolean supportsRate(int rate);

    /** The ring buffer */
    Memory getBuffer();

    /** Its size in bytes */
    int getBufferSize();

    /**
     * The device interrupts after so many bytes. The handler clears what has been played, so that
     * nothing is heard twice if the thread of the mixer has to wait long for the processor.
     */
    int getFragmentSize();

    /** Set the sample rate and go to the start of the ring buffer; the output must be stopped */
    void prepare(int rate);

    void start();

    void stop();

    /** The offset in the ring buffer that the device reads now */
    int getPosition();

    /** With each interrupt the variable gets the value and the threads waiting for it go on */
    void setWakeup(AtomicVariable variable, Object value);

    /** The number of interrupts so far */
    int getInterruptCount();

    /** Called now and then while something plays, for example to look for headphones */
    void poll();
}
