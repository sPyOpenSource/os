package jx.sound;

import jx.zero.AtomicVariable;
import jx.zero.CPUManager;
import jx.zero.Clock;
import jx.zero.IRQ;
import jx.zero.InitialNaming;
import jx.zero.Naming;

/**
 * The sounds of the desktop, for programs: SystemSounds.play(SoundSystem.CLICK).
 *
 * play() only leaves a note for a thread, so that the thread that handles the mouse never waits for
 * the sound service. Without a sound device nothing happens.
 */
public final class SystemSounds implements Runnable {

    /** Wait so long for the sound service to play the startup sound: the desktop can be faster */
    private static final int STARTUP_WAIT_MILLIS = 5000;

    private static SystemSounds instance;

    private final Naming naming = InitialNaming.getInitialNaming();
    private final CPUManager cpuManager = (CPUManager) naming.lookup("CPUManager");
    private final AtomicVariable wakeup = cpuManager.getAtomicVariable();
    private final Object waiting = new Object();
    private final Object signal = new Object();
    private final boolean[] wanted = new boolean[SoundSystem.SYSTEM_SOUNDS];
    private SoundSystem sound;

    private SystemSounds() {
        wakeup.set(signal);
        wakeup.activateListMode();
    }

    /** @param which SoundSystem.STARTUP, SHUTDOWN, CLICK, ERROR or NOTIFY */
    public static void play(int which) {
        final SystemSounds sounds = getInstance();
        sounds.wanted[which] = true;
        sounds.wakeup.atomicUpdateUnblock(sounds.signal, null);
    }

    /** Play a sound and return when it has been heard, or after maxMillis. */
    public static void playAndWait(int which, int maxMillis) {
        final Naming naming = InitialNaming.getInitialNaming();
        final SoundSystem sound = (SoundSystem) naming.lookup(SoundSystem.PORTAL_NAME);
        if (sound == null || !sound.playSystemSound(which)) {
            return;
        }
        final CPUManager cpuManager = (CPUManager) naming.lookup("CPUManager");
        final Clock clock = (Clock) naming.lookup("Clock");
        final int start = clock.getTimeInMillis();
        while (sound.isPlaying() && clock.getTimeInMillis() - start < maxMillis) {
            cpuManager.yield();
        }
    }

    private static SystemSounds getInstance() {
        if (instance == null) {
            final SystemSounds created = new SystemSounds();
            final IRQ irq = (IRQ) created.naming.lookup("IRQ");
            irq.disableAll();
            final boolean first = instance == null;
            if (first) {
                instance = created;
            }
            irq.enableAll();
            if (first) {
                new Thread(created, "SystemSounds").start();
            }
        }
        return instance;
    }

    private void findSound(int maxMillis) {
        final Clock clock = (Clock) naming.lookup("Clock");
        final int start = clock.getTimeInMillis();
        while (sound == null) {
            sound = (SoundSystem) naming.lookup(SoundSystem.PORTAL_NAME);
            if (clock.getTimeInMillis() - start >= maxMillis) {
                return;
            }
            cpuManager.yield();
        }
    }

    @Override
    public void run() {
        while (true) {
            // First this, then the work: what happens meanwhile is not lost
            wakeup.set(waiting);
            for (int i = 0; i < wanted.length; i++) {
                if (wanted[i]) {
                    wanted[i] = false;
                    findSound(i == SoundSystem.STARTUP ? STARTUP_WAIT_MILLIS : 0);
                    if (sound != null) {
                        sound.playSystemSound(i);
                    }
                }
            }
            wakeup.blockIfEqual(waiting);
        }
    }
}
