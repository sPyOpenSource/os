package jx.sound;

import jx.fs.FS;
import jx.fs.Node;
import jx.zero.Debug;
import jx.zero.InitialNaming;
import jx.zero.LookupHelper;
import jx.zero.Memory;
import jx.zero.MemoryManager;
import jx.zero.Naming;

/**
 * Plays a WAV file from the USB stick: PCM with 8, 16, 24 or 32 bits, one or two channels.
 *
 * As a component of boot.rc: StartClass = jx/sound/WavPlayer, InitLib = init2.jll, Args = the files.
 */
public final class WavPlayer implements Runnable {

    static final String FS_PORTAL = "USBFS";

    private static final int CHUNK = 32 * 1024;
    /** Read so much before the start, a short file completely: the stick can be slow for a while */
    private static final int READ_AHEAD = 1024 * 1024;
    private static final int RIFF = 0x46464952;
    private static final int WAVE = 0x45564157;
    private static final int FMT = 0x20746D66;
    private static final int DATA = 0x61746164;
    private static final int FORMAT_PCM = 1;
    private static final int FORMAT_EXTENSIBLE = 0xFFFE;

    private final SoundSystem sound;
    private final FS fs;
    /** The whole file, instead of one on the stick, or null */
    private final Memory image;
    private final String fileName;
    private final Memory buffer;

    private Node file;
    private int length;
    private int rate;
    private int channels;
    /** Bytes of one sample */
    private int width;
    private int dataStart;
    private int dataLength;

    public WavPlayer(SoundSystem sound, FS fs, String fileName) {
        this(sound, fs, null, fileName);
    }

    /** For a file that is in memory, see {@link #toClip} */
    WavPlayer(SoundSystem sound, Memory image, String fileName) {
        this(sound, null, image, fileName);
    }

    private WavPlayer(SoundSystem sound, FS fs, Memory image, String fileName) {
        this.sound = sound;
        this.fs = fs;
        this.image = image;
        String name = fileName;
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        this.fileName = name;
        this.buffer = ((MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager")).alloc(CHUNK);
    }

    public static void main(String[] args) {
        final Naming naming = InitialNaming.getInitialNaming();
        final SoundSystem sound = (SoundSystem) naming.lookup(SoundSystem.PORTAL_NAME);
        if (sound == null) {
            Debug.out.println("WavPlayer: no sound device");
            return;
        }
        final FS fs = (FS) LookupHelper.waitUntilPortalAvailable(naming, FS_PORTAL);
        for (int i = 0; i < args.length; i++) {
            new WavPlayer(sound, fs, args[i]).run();
        }
    }

    public static boolean exists(FS fs, String fileName) {
        try {
            return fs.lookup(fileName) != null;
        } catch (Throwable t) {
            return false; // the file systems report a missing file in different ways
        }
    }

    /** The samples of a file in memory, without a copy: 16 bits only */
    SoundClip toClip() throws Exception {
        length = image.size();
        readHeader();
        if (width != 2) {
            throw new Exception("not 16 bits");
        }
        return new SoundClip(image, dataStart, dataLength - dataLength % (2 * channels), rate, channels);
    }

    /** Play the file and return when it has been heard. */
    @Override
    public void run() {
        SoundOutput output = null;
        try {
            if (!exists(fs, fileName)) {
                throw new Exception("not found on the USB stick");
            }
            file = fs.lookup(fileName);
            length = file.getLength();
            readHeader();
            output = SoundOutput.open(sound, rate, channels);
            if (output == null) {
                throw new Exception("cannot open an output for " + rate + " Hz");
            }
            Debug.out.println("WavPlayer: " + fileName + ": " + rate + " Hz, " + 8 * width + " bits, "
                + channels + (channels == 1 ? " channel, " : " channels, ")
                + dataLength / (channels * width) + " frames");
            play(output);
            output.finish();
            Debug.out.println("WavPlayer: " + fileName + ": finished, "
                + output.getStream().getUnderruns() + " underruns");
        } catch (Throwable t) {
            Debug.out.println("WavPlayer: " + fileName + ": " + t.getMessage());
            if (output != null) {
                output.getStream().stop();
            }
        }
    }

    private void play(SoundOutput output) throws Exception {
        final int frame = channels * width;
        // Whole frames that still fit when 8 bits become 16
        final int most = (width == 1 ? CHUNK / 2 : CHUNK) / frame * frame;
        final int end = dataStart + dataLength / frame * frame;
        int position = dataStart;
        final int ahead = Math.min(READ_AHEAD, (end - position) / width * 2);
        final Memory first = ((MemoryManager) InitialNaming.getInitialNaming()
            .lookup("MemoryManager")).alloc(ahead);
        int filled = 0;
        while (position < end) {
            final int count = Math.min(most, end - position);
            read(position, count);
            final int bytes = convert(count);
            position += count;
            if (filled >= 0 && filled + bytes <= ahead) {
                first.copyFromMemory(buffer, 0, filled, bytes);
                filled += bytes;
                if (position < end) {
                    continue;
                }
                write(output, first, filled);
            } else {
                if (filled > 0) {
                    write(output, first, filled);
                }
                write(output, buffer, bytes);
            }
            filled = -1;
        }
    }

    private static void write(SoundOutput output, Memory samples, int length) throws Exception {
        if (!output.write(samples, 0, length)) {
            throw new Exception("the output was closed");
        }
    }

    /** Make 16-bit samples of what is in the buffer. @return the new number of bytes */
    private int convert(int count) {
        final int samples = count / width;
        switch (width) {
            case 1: // the only format without sign
                for (int i = samples - 1; i >= 0; i--) {
                    buffer.set16(i, (short) (((buffer.get8(i) & 0xFF) - 128) << 8));
                }
                break;
            case 2:
                break;
            default:
                for (int i = 0; i < samples; i++) {
                    final int high = (i + 1) * width - 1;
                    buffer.set16(i, (short) (buffer.get8(high) << 8 | buffer.get8(high - 1) & 0xFF));
                }
                break;
        }
        return samples * 2;
    }

    private void readHeader() throws Exception {
        if (length < 12) {
            throw new Exception("not a WAV file");
        }
        read(0, 12);
        if (int32(0) != RIFF || int32(8) != WAVE) {
            throw new Exception("not a WAV file");
        }
        int position = 12;
        while (position >= 0 && position <= length - 8) {
            read(position, 8);
            final int type = int32(0);
            final int size = int32(4);
            position += 8;
            if (type == FMT) {
                if (size < 16 || size > CHUNK || size > length - position) {
                    throw new Exception("damaged header");
                }
                read(position, size);
                readFormat(size);
            } else if (type == DATA) {
                if (rate == 0) {
                    throw new Exception("no format before the samples");
                }
                dataStart = position;
                // A program that did not know the size when it started leaves 0 or -1
                dataLength = size <= 0 || size > length - position ? length - position : size;
                return;
            } else if (size < 0) {
                break;
            }
            position += size + (size & 1);
        }
        throw new Exception("no samples");
    }

    private void readFormat(int size) throws Exception {
        int format = int16(0);
        if (format == FORMAT_EXTENSIBLE && size >= 26) {
            format = int16(24);
        }
        final int bits = int16(14);
        channels = int16(2);
        rate = int32(4);
        width = bits / 8;
        if (format != FORMAT_PCM || bits % 8 != 0 || width < 1 || width > 4) {
            throw new Exception("only PCM is supported, not format " + format + " with " + bits + " bits");
        }
        if (channels < 1 || channels > 2) {
            throw new Exception(channels + " channels are not supported");
        }
    }

    private void read(int position, int count) throws Exception {
        if (image != null) {
            buffer.copyFromMemory(image, position, 0, count);
            return;
        }
        int done = 0;
        while (done < count) {
            // Into the start of the buffer only: the file system has no offset for it
            final Memory target = done == 0 ? buffer
                : ((MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager")).alloc(count - done);
            final int n = file.read(target, position + done, count - done);
            if (n <= 0) {
                throw new Exception("cannot read at " + (position + done) + " of " + length);
            }
            if (done > 0) {
                buffer.copyFromMemory(target, 0, done, n);
            }
            done += n;
        }
    }

    private int int16(int offset) {
        return buffer.get8(offset) & 0xFF | (buffer.get8(offset + 1) & 0xFF) << 8;
    }

    private int int32(int offset) {
        return int16(offset) | int16(offset + 2) << 16;
    }
}
