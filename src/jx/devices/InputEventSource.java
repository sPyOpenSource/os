package jx.devices;

import jx.zero.Portal;

/**
 * Keyboards and mice of another domain, as one stream of events for one reader.
 *
 * <p>An event is an int:
 * <ul>
 * <li>key: {@link #KEY}, {@link #KEY_PRESSED} if it goes down, and the HID usage (page 7) in the low byte</li>
 * <li>mouse: {@link #MOUSE}, the buttons that are down (bit 0 left, 1 right, 2 middle) from
 * {@link #BUTTON_SHIFT}, and the movement since the last event: x in the low {@link #DELTA_BITS} bits,
 * y in the next ones, both signed, y down</li>
 * </ul>
 */
public interface InputEventSource extends Portal {
    int KEY = 0x10000000;
    int KEY_PRESSED = 0x100;
    int MOUSE = 0x20000000;
    int BUTTON_SHIFT = 24;
    int DELTA_BITS = 12;

    /**
     * Wait for the next event.
     * @return 
     */
    int readEvent();
}
