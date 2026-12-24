package jx.sound;

import jx.zero.Portal;

/**
 * The sound service, registered in the naming service as {@link #PORTAL_NAME} on a machine with a
 * supported sound device; without one the name stays unknown.
 *
 * Several streams can play at once, they are mixed. No method blocks for long: the calls are safe
 * for a thread that has to answer the user.
 */
public interface SoundSystem extends Portal {

    /** The name of the portal in the naming service */
    String PORTAL_NAME = "Sound";

    /** The sounds of the desktop, for {@link #playSystemSound} */
    int STARTUP = 0;
    int SHUTDOWN = 1;
    int CLICK = 2;
    int ERROR = 3;
    int NOTIFY = 4;
    /** How many there are */
    int SYSTEM_SOUNDS = 5;

    /** The name of the sound device */
    String getDeviceName();

    /**
     * Open an output for signed 16-bit samples, little endian; with two channels left and right
     * alternate.
     *
     * The first stream sets the sample rate of the device, if the device supports it; a stream
     * with another rate that plays at the same time is converted.
     *
     * @param sampleRate frames per second, from 8000 to 192000
     * @param channels 1 (heard on both sides) or 2
     * @return the stream, or null if the format is not supported or too many streams are open
     */
    SoundStream open(int sampleRate, int channels);

    /**
     * Play a WAV file from the USB stick in the background.
     *
     * @return false if there is no stick yet, or if too many streams are open; a file that is
     *         missing or not playable is reported on the console only
     */
    boolean play(String fileName);

    /**
     * Play one of the sounds of the desktop in the background; {@link SystemSounds} is the easy way.
     *
     * @param which STARTUP, SHUTDOWN, CLICK, ERROR or NOTIFY
     * @return false if this sound is not in the boot image, or if too many streams are open
     */
    boolean playSystemSound(int which);

    /** Is there still something to hear, or is a stream open? */
    boolean isPlaying();

    /** @param percent the volume of everything, from 0 to 100 */
    void setVolume(int percent);

    int getVolume();

    void setMute(boolean mute);

    boolean isMuted();
}
