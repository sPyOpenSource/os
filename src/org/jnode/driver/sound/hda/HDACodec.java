package org.jnode.driver.sound.hda;

import java.util.Vector;

import jx.zero.Debug;

import org.jnode.util.NumberUtils;

/**
 * A codec at an HD Audio link: a graph of nodes (widgets). For each connector that can be heard,
 * the shortest way back to a converter is opened, and all these converters play the same stream.
 */
final class HDACodec {

    // verbs with 8 bits of data
    private static final int GET_PARAMETER = 0xF00;
    private static final int SELECT_CONNECTION = 0x701;
    private static final int GET_CONNECTIONS = 0xF02;
    private static final int SET_POWER = 0x705;
    private static final int SET_STREAM = 0x706;
    private static final int SET_PIN = 0x707;
    private static final int GET_PIN_SENSE = 0xF09;
    private static final int SET_EAPD = 0x70C;
    private static final int GET_EAPD = 0xF0C;
    private static final int GET_CONFIGURATION = 0xF1C;
    // verbs with 16 bits of data
    private static final int SET_FORMAT = 0x2;
    private static final int SET_AMPLIFIER = 0x3;

    private static final int PARAM_VENDOR = 0x00;
    private static final int PARAM_NODES = 0x04;
    private static final int PARAM_FUNCTION = 0x05;
    private static final int PARAM_WIDGET = 0x09;
    private static final int PARAM_RATES = 0x0A;
    private static final int PARAM_PIN = 0x0C;
    private static final int PARAM_AMP_IN = 0x0D;
    private static final int PARAM_CONNECTIONS = 0x0E;
    private static final int PARAM_AMP_OUT = 0x12;

    private static final int FUNCTION_AUDIO = 1;

    private static final int TYPE_CONVERTER = 0;
    private static final int TYPE_MIXER = 2;
    private static final int TYPE_PIN = 4;

    private static final int CAP_AMP_IN = 1 << 1;
    private static final int CAP_AMP_OUT = 1 << 2;
    private static final int CAP_AMP_OWN = 1 << 3;
    private static final int CAP_FORMAT_OWN = 1 << 4;
    private static final int CAP_CONNECTIONS = 1 << 8;
    private static final int CAP_DIGITAL = 1 << 9;

    private static final int PIN_DETECT = 1 << 2;
    private static final int PIN_HEADPHONES = 1 << 3;
    private static final int PIN_OUT = 1 << 4;
    private static final int PIN_EAPD = 1 << 16;
    private static final int PIN_ENABLE_OUT = 0x40;
    private static final int PIN_ENABLE_HEADPHONES = 0x80;

    private static final int AMP_OUT = 0x8000;
    private static final int AMP_IN = 0x4000;
    private static final int AMP_BOTH_SIDES = 0x3000;
    private static final int AMP_MUTE = 0x80;

    // default devices in the configuration of a pin
    private static final int DEVICE_LINE_OUT = 0;
    private static final int DEVICE_SPEAKER = 1;
    private static final int DEVICE_HEADPHONES = 2;

    private static final int MAX_DEPTH = 6;

    private final HDAController controller;
    private final int address;
    private int vendor;
    private int functionGroup;
    private int firstNode;
    private int[] caps;
    private int[][] connections;
    /** Nodes on an open way: they are not set up differently for the next one */
    private boolean[] used;

    /** Converters that play: as Integer */
    private final Vector converters = new Vector();
    private final Vector speakers = new Vector();
    private final Vector headphones = new Vector();
    private int rates = -1;
    private boolean headphonesIn;

    HDACodec(HDAController controller, int address) {
        this.controller = controller;
        this.address = address;
    }

    String getName() {
        return "codec " + NumberUtils.hex(vendor, 8);
    }

    /** @return false if this codec has no analog output, as those of HDMI connectors or modems */
    boolean init() {
        vendor = parameter(0, PARAM_VENDOR);
        final int groups = parameter(0, PARAM_NODES);
        final int first = groups >> 16 & 0xFF;
        final int count = groups & 0xFF;
        for (int node = first; node < first + count && functionGroup == 0; node++) {
            if ((parameter(node, PARAM_FUNCTION) & 0x7F) == FUNCTION_AUDIO) {
                functionGroup = node;
            }
        }
        if (functionGroup == 0) {
            return false;
        }
        verb(functionGroup, SET_POWER, 0);
        controller.delay(10);
        readNodes();

        // Prefer what the manufacturer of the machine has connected
        for (int i = 0; i < caps.length; i++) {
            openPin(firstNode + i, true);
        }
        if (converters.size() == 0) {
            for (int i = 0; i < caps.length; i++) {
                openPin(firstNode + i, false);
            }
        }
        if (converters.size() == 0) {
            Debug.out.println("HDA: " + getName() + " at address " + address + " has no analog output");
            return false;
        }
        updateHeadphones();
        return true;
    }

    private void readNodes() {
        final int nodes = parameter(functionGroup, PARAM_NODES);
        firstNode = nodes >> 16 & 0xFF;
        final int count = nodes & 0xFF;
        caps = new int[count];
        connections = new int[count][];
        used = new boolean[count];
        for (int i = 0; i < count; i++) {
            caps[i] = parameter(firstNode + i, PARAM_WIDGET);
            connections[i] = (caps[i] & CAP_CONNECTIONS) != 0
                ? readConnections(firstNode + i) : new int[0];
        }
    }

    private int[] readConnections(int node) {
        final int parameter = parameter(node, PARAM_CONNECTIONS);
        final boolean isLong = (parameter & 0x80) != 0;
        final int length = parameter & 0x7F;
        final int bits = isLong ? 16 : 8;
        final int perAnswer = 32 / bits;
        final int rangeBit = 1 << bits - 1;
        // Entries can be ranges, so there can be more nodes than entries
        final int[] found = new int[256];
        int count = 0;
        int previous = 0;
        for (int i = 0; i < length; i += perAnswer) {
            final int answer = verb(node, GET_CONNECTIONS, i);
            for (int j = 0; j < perAnswer && i + j < length; j++) {
                final int entry = answer >> j * bits & (1 << bits) - 1;
                final int target = entry & rangeBit - 1;
                if ((entry & rangeBit) != 0 && i + j > 0) {
                    for (int n = previous + 1; n <= target && count < found.length; n++) {
                        found[count++] = n;
                    }
                } else if (count < found.length) {
                    found[count++] = target;
                }
                previous = target;
            }
        }
        final int[] result = new int[count];
        for (int i = 0; i < count; i++) {
            result[i] = found[i];
        }
        return result;
    }

    // ---------------------------------------------------------------- the way to a pin

    private void openPin(int pin, boolean connectedOnly) {
        final int widget = caps[pin - firstNode];
        if (type(widget) != TYPE_PIN || (widget & CAP_DIGITAL) != 0) {
            return;
        }
        final int pinCaps = parameter(pin, PARAM_PIN);
        if ((pinCaps & PIN_OUT) == 0) {
            return;
        }
        final int configuration = verb(pin, GET_CONFIGURATION, 0);
        final int device = configuration >> 20 & 0xF;
        if (connectedOnly && ((configuration >>> 30) == 1
            || device != DEVICE_LINE_OUT && device != DEVICE_SPEAKER && device != DEVICE_HEADPHONES)) {
            return;
        }
        final int[] way = new int[MAX_DEPTH + 1];
        for (int depth = 1; depth <= MAX_DEPTH; depth++) {
            if (find(pin, way, 0, depth)) {
                open(way, depth);
                verb(pin, SET_PIN, PIN_ENABLE_OUT
                    | (device == DEVICE_HEADPHONES && (pinCaps & PIN_HEADPHONES) != 0 ? PIN_ENABLE_HEADPHONES : 0));
                if ((pinCaps & PIN_EAPD) != 0) {
                    // The external amplifier of the loudspeakers
                    verb(pin, SET_EAPD, verb(pin, GET_EAPD, 0) & 0xFF | 2);
                }
                final Integer number = new Integer(pin);
                if (device == DEVICE_SPEAKER) {
                    speakers.addElement(number);
                } else if (device == DEVICE_HEADPHONES && (pinCaps & PIN_DETECT) != 0
                    && (configuration >> 8 & 1) == 0) {
                    headphones.addElement(number);
                }
                Debug.out.println("HDA: " + (device == DEVICE_SPEAKER ? "loudspeaker"
                    : device == DEVICE_HEADPHONES ? "headphones" : "line out")
                    + " at node " + pin + ", converter " + way[depth]);
                return;
            }
        }
    }

    /** Look for an analog converter exactly depth steps behind the node; way gets the nodes. */
    private boolean find(int node, int[] way, int step, int depth) {
        final int i = node - firstNode;
        if (i < 0 || i >= caps.length) {
            return false;
        }
        way[step] = node;
        final int type = type(caps[i]);
        if (step == depth) {
            return type == TYPE_CONVERTER && (caps[i] & CAP_DIGITAL) == 0;
        }
        // Selectors and mixers lead further, another pin does not
        if (step > 0 && type != TYPE_MIXER && type != TYPE_MIXER + 1) {
            return false;
        }
        final int[] sources = connections[i];
        for (int j = 0; j < sources.length; j++) {
            if (find(sources[j], way, step + 1, depth)) {
                return true;
            }
        }
        return false;
    }

    private void open(int[] way, int depth) {
        for (int step = 0; step <= depth; step++) {
            final int node = way[step];
            final int i = node - firstNode;
            verb(node, SET_POWER, 0);
            if ((caps[i] & CAP_AMP_OUT) != 0) {
                setAmplifier(node, AMP_OUT, 0, true);
            }
            if (step == depth) {
                break;
            }
            final int[] sources = connections[i];
            int source = 0;
            while (sources[source] != way[step + 1]) {
                source++;
            }
            final boolean mixer = type(caps[i]) == TYPE_MIXER;
            if (!mixer && sources.length > 1) {
                verb(node, SELECT_CONNECTION, source);
            }
            if ((caps[i] & CAP_AMP_IN) != 0) {
                if (mixer && !used[i]) {
                    // Nothing from the microphone or the beeper
                    for (int j = 0; j < sources.length; j++) {
                        setAmplifier(node, AMP_IN, j, false);
                    }
                }
                setAmplifier(node, AMP_IN, type(caps[i]) == TYPE_PIN ? 0 : source, true);
            }
            used[i] = true;
        }
        final Integer converter = new Integer(way[depth]);
        if (!converters.contains(converter)) {
            converters.addElement(converter);
            final int own = (caps[way[depth] - firstNode] & CAP_FORMAT_OWN) != 0
                ? parameter(way[depth], PARAM_RATES) : 0;
            rates &= own != 0 ? own : parameter(functionGroup, PARAM_RATES);
        }
    }

    /** Neither louder nor softer than the samples (0 dB), or silent */
    private void setAmplifier(int node, int direction, int index, boolean on) {
        final int param = direction == AMP_OUT ? PARAM_AMP_OUT : PARAM_AMP_IN;
        final int owner = (caps[node - firstNode] & CAP_AMP_OWN) != 0 ? node : functionGroup;
        final int amp = parameter(owner, param);
        final int gain = Math.min(amp & 0x7F, amp >> 8 & 0x7F);
        controller.command(address, node << 20 | SET_AMPLIFIER << 16
            | direction | AMP_BOTH_SIDES | index << 8 | (on ? gain : AMP_MUTE));
    }

    // ---------------------------------------------------------------- while playing

    boolean supportsRate(int rate) {
        return (rates & HDAFormat.rateBit(rate)) != 0;
    }

    void setFormat(int format) {
        for (int i = 0; i < converters.size(); i++) {
            final int node = ((Integer) converters.elementAt(i)).intValue();
            controller.command(address, node << 20 | SET_FORMAT << 16 | format);
            verb(node, SET_STREAM, HDAController.STREAM_TAG << 4);
        }
    }

    /** The loudspeakers are silent while headphones are plugged in. */
    void updateHeadphones() {
        if (headphones.size() == 0 || speakers.size() == 0) {
            return;
        }
        boolean in = false;
        for (int i = 0; i < headphones.size(); i++) {
            in |= verb(((Integer) headphones.elementAt(i)).intValue(), GET_PIN_SENSE, 0) < 0;
        }
        if (in != headphonesIn) {
            headphonesIn = in;
            for (int i = 0; i < speakers.size(); i++) {
                verb(((Integer) speakers.elementAt(i)).intValue(), SET_PIN, in ? 0 : PIN_ENABLE_OUT);
            }
            Debug.out.println("HDA: headphones " + (in ? "plugged in" : "removed"));
        }
    }

    // ---------------------------------------------------------------- commands

    private static int type(int widget) {
        return widget >> 20 & 0xF;
    }

    private int parameter(int node, int parameter) {
        return verb(node, GET_PARAMETER, parameter);
    }

    private int verb(int node, int verb, int data) {
        return controller.command(address, node << 20 | verb << 8 | data);
    }
}
