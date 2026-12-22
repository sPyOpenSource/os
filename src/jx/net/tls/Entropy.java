package jx.net.tls;

import jx.zero.Clock;
import jx.zero.HardwareRandom;
import jx.zero.InitialNaming;

/**
 * Random bytes for keys. The pool is a hash of numbers from the processor's random number
 * generator, if it has one, of its cycle counter, read again and again while other threads and
 * interrupts come in between, and of whatever else is added, such as the seed that the last boot
 * has left on the disk. No single source has to be trusted: none of them can make the pool worse.
 */
public final class Entropy {

    private static byte[] pool = new byte[Sha256.LENGTH];
    private static int counter;
    private static boolean searched;
    private static HardwareRandom hardware;

    private Entropy() {
    }

    /** Mixes something into the pool; it can only get better */
    public static void add(byte[] data) {
        pool = Sha256.hash(Bytes.concat(pool, data));
    }

    /**
     * Mixes 256 bits from the processor's random number generator in.
     * @return false if it has none, or if it has failed
     */
    public static boolean addHardware() {
        if (!searched) {
            hardware = (HardwareRandom) InitialNaming.getInitialNaming().lookup("HardwareRandom");
            searched = true;
        }
        if (hardware == null) {
            return false; // an older kernel
        }
        final int[] words = new int[8];
        final int count = hardware.read(words);
        final byte[] data = new byte[4 * words.length];
        for (int i = 0; i < words.length; i++) {
            Bytes.put32(data, 4 * i, words[i]);
        }
        add(data);
        return count == words.length;
    }

    /** Mixes the present time in, and how long it takes to give the processor away */
    public static void stir(int count) {
        final Clock clock = (Clock) InitialNaming.getInitialNaming().lookup("Clock");
        final byte[] samples = new byte[4 * count + 4];
        for (int i = 0; i < count; i++) {
            Bytes.put32(samples, 4 * i, clock.getTicks_low());
            Thread.yield();
        }
        Bytes.put32(samples, 4 * count, clock.getTicks_high());
        add(samples);
    }

    /** 32 bytes that say nothing about the pool or about the bytes before and after */
    public static byte[] next() {
        addHardware();
        stir(8);
        counter++;
        final byte[] input = new byte[Sha256.LENGTH + 5];
        System.arraycopy(pool, 0, input, 0, Sha256.LENGTH);
        Bytes.put32(input, Sha256.LENGTH, counter);
        input[Sha256.LENGTH + 4] = 1;
        final byte[] out = Sha256.hash(input);
        input[Sha256.LENGTH + 4] = 2;
        pool = Sha256.hash(input);
        return out;
    }
}
