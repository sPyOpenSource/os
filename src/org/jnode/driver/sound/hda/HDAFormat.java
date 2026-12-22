package org.jnode.driver.sound.hda;

/** The stream format of HD Audio, the same number for the controller and the codecs. */
final class HDAFormat {

    /** 16 bits, two channels */
    private static final int STEREO_16 = 0x11;
    private static final int BASE_44100 = 0x4000;

    private HDAFormat() {
    }

    /** @return the format of 16-bit stereo samples, or -1 for a rate that does not exist there */
    static int of(int rate) {
        switch (rate) {
            case 8000:
                return STEREO_16 | 5 << 8;
            case 11025:
                return STEREO_16 | BASE_44100 | 3 << 8;
            case 16000:
                return STEREO_16 | 2 << 8;
            case 22050:
                return STEREO_16 | BASE_44100 | 1 << 8;
            case 32000:
                return STEREO_16 | 1 << 11 | 2 << 8;
            case 44100:
                return STEREO_16 | BASE_44100;
            case 48000:
                return STEREO_16;
            case 88200:
                return STEREO_16 | BASE_44100 | 1 << 11;
            case 96000:
                return STEREO_16 | 1 << 11;
            case 176400:
                return STEREO_16 | BASE_44100 | 3 << 11;
            case 192000:
                return STEREO_16 | 3 << 11;
            default:
                return -1;
        }
    }

    /** @return the bit for a rate in the parameter "supported PCM size, rates", or 0 */
    static int rateBit(int rate) {
        switch (rate) {
            case 8000:
                return 1;
            case 11025:
                return 1 << 1;
            case 16000:
                return 1 << 2;
            case 22050:
                return 1 << 3;
            case 32000:
                return 1 << 4;
            case 44100:
                return 1 << 5;
            case 48000:
                return 1 << 6;
            case 88200:
                return 1 << 7;
            case 96000:
                return 1 << 8;
            case 176400:
                return 1 << 9;
            case 192000:
                return 1 << 10;
            default:
                return 0;
        }
    }
}
