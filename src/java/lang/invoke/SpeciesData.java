/*
 * Copyright (c) 2008, 2012, Oracle and/or its affiliates. All rights reserved.
 * ORACLE PROPRIETARY/CONFIDENTIAL. Use is subject to license terms.
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 *
 */

package java.lang.invoke;

/**
 * Minimal stub of {@code java.lang.invoke.SpeciesData} for JCore's
 * {@code java.lang.invoke} reimplementation.
 * <p>
 * In the full JDK this describes the primitive/value type species of a
 * method handle and provides factory methods for {@code BoundMethodHandle}
 * subclasses. In this minimal reimplementation all of those entry points
 * are stubs; {@link SimpleMethodHandle} only ever returns {@link #EMPTY}
 * and throws {@link UnsupportedOperationException} from its
 * {@code copyWithExtend*} methods anyway.
 *
 * @author John Rose, JSR 292 EG (adapted for JCore)
 */
public class SpeciesData {

    /** The empty species, used when no primitive binding is present. */
    public static final SpeciesData EMPTY = new SpeciesData();

    private SpeciesData() { }

    /**
     * Stub: produces a species extended with the given primitive type.
     * Not supported in this minimal reimplementation.
     */
    public SpeciesData extendWith(Class<?> type) {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    /**
     * Stub: the reflective constructor for this species.
     * Not supported in this minimal reimplementation.
     */
    public Object constructor() {
        throw new UnsupportedOperationException("Not supported yet.");
    }
}
