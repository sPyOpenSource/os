package jx.sound;

import jx.zero.Debug;
import jx.zero.InitialNaming;
import jx.zero.Memory;
import jx.zero.MemoryManager;

/**
 * A sine tone, to hear whether the output works.
 *
 * As a component of boot.rc: StartClass = jx/sound/ToneGenerator, InitLib = init2.jll,
 * Args = frequency in Hz, duration in milliseconds, sample rate
 */
public final class ToneGenerator {

    private static final int CHUNK_FRAMES = 2048;
    /** 40 percent of the full scale */
    private static final int AMPLITUDE = 13107;
    /** Fade in and out, without clicks */
    private static final int FADE_MILLIS = 10;

    private ToneGenerator() {
    }

    public static void main(String[] args) {
        final SoundSystem sound =
            (SoundSystem) InitialNaming.getInitialNaming().lookup(SoundSystem.PORTAL_NAME);
        if (sound == null) {
            Debug.out.println("ToneGenerator: no sound device");
            return;
        }
        play(sound, number(args, 0, 440), number(args, 1, 1000), number(args, 2, 48000));
    }

    private static int number(String[] args, int index, int standard) {
        return args != null && args.length > index ? Integer.parseInt(args[index].trim()) : standard;
    }

    /**
     * Play a tone and return when it has been heard.
     *
     * @return false if the sound service could not play it
     */
    public static boolean play(SoundSystem sound, int frequency, int millis, int rate) {
        final SoundOutput output = rate > 48000 ? null : SoundOutput.open(sound, rate, 2);
        if (output == null) {
            return false;
        }
        final Memory buffer = ((MemoryManager) InitialNaming.getInitialNaming()
            .lookup("MemoryManager")).alloc(CHUNK_FRAMES * 4);
        final int frames = rate / 100 * (millis / 10);
        final int fade = rate * FADE_MILLIS / 1000;
        int phase = 0; // of a period, in units of 1 / rate
        int done = 0;
        while (done < frames) {
            final int count = Math.min(CHUNK_FRAMES, frames - done);
            for (int i = 0; i < count; i++) {
                final int edge = Math.min(done + i, frames - 1 - done - i);
                int amplitude = AMPLITUDE;
                if (edge < fade) {
                    amplitude = AMPLITUDE * edge / fade;
                }
                final int sample = sine((phase << 15) / rate) * amplitude >> 15;
                buffer.set32(i, sample << 16 | sample & 0xFFFF);
                phase += frequency;
                while (phase >= rate) {
                    phase -= rate;
                }
            }
            if (!output.write(buffer, 0, count * 4)) {
                return false;
            }
            done += count;
        }
        output.finish();
        return true;
    }

    /**
     * Without floating point, with an error below 0.0002.
     *
     * @param angle 32768 is a full circle
     * @return from -32767 to 32767
     */
    static int sine(int angle) {
        final int half = angle & 0x3FFF;
        // x is 0 to 32768 for 0 to 90 degrees
        final int x = (half < 0x2000 ? half : 0x4000 - half) << 2;
        final int square = x * x >> 15;
        // sin(pi / 2 * x) = 1.57079 x - 0.64589 x^3 + 0.07943 x^5 - 0.00433 x^7
        int sum = 2603 - (142 * square >> 15);
        sum = 21164 - (sum * square >> 15);
        sum = 51472 - (sum * square >> 15);
        final int value = Math.min(32767, x * (sum >> 1) >> 14);
        return (angle & 0x4000) == 0 ? value : -value;
    }
}
