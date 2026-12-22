package jx.sound;

import jx.zero.Memory;

/** A short sound that stays in memory: signed 16-bit samples, little endian. */
final class SoundClip {

    final Memory samples;
    final int offset;
    final int length;
    final int rate;
    final int channels;

    SoundClip(Memory samples, int offset, int length, int rate, int channels) {
        this.samples = samples;
        this.offset = offset;
        this.length = length;
        this.rate = rate;
        this.channels = channels;
    }
}
