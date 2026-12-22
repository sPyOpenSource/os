package jx.net.tls;

import jx.zero.Clock;
import jx.zero.InitialNaming;

/**
 * Random bytes for keys. There is no hardware random source here: the pool is a hash of the
 * processor's cycle counter, read again and again while other threads and interrupts come in
 * between, and of whatever else is added, such as the seed that the last boot has left on the disk.
 */
public final class Entropy {

    private static byte[] pool = new byte[Sha256.LENGTH];
    private static int counter;

    private Entropy() {
    }

    /** Mixes something into the pool; it can only get better */
    public static void add(byte[] data) {
        pool = Sha256.hash(Bytes.concat(pool, data));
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
