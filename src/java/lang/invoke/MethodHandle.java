/*
 * Copyright (c) 2008, 2012, Oracle and/or its affiliates. All rights reserved.
 * ORACLE PROPRIETARY/CONFIDENTIAL. Use is subject to license terms.
 */

package java.lang.invoke;

/**
 * The base class for method handles in JCore's {@code java.lang.invoke}
 * reimplementation. A method handle is a typed, directly executable reference
 * to an underlying method, constructor, field, or similar low-level operation,
 * described by a {@link MethodType} and an optional {@link LambdaForm}.
 * <p>
 * This is a minimal reimplementation supporting JCore's AOT-compiled runtime.
 * Actual invocation is performed by the runtime; the reflective/combinator
 * entry points here are stubs.
 *
 * @author John Rose, JSR 292 EG (adapted for JCore)
 */
public class MethodHandle {

    final MethodType type;
    final LambdaForm form;

    MethodHandle(MethodType type, LambdaForm form) {
        this.type = type;
        this.form = form;
    }

    /**
     * The method type of this handle: its return and parameter types.
     */
    public MethodType type() {
        return type;
    }

    /**
     * The LambdaForm describing this handle's behavior, or {@code null}.
     */
    public LambdaForm form() {
        return form;
    }

    /**
     * Signature-polymorphic invocation. Handled by the AOT runtime, not by
     * this stub implementation.
     */
    /*non-public*/ Object invokeExact(Object... args) {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    /**
     * Signature-polymorphic invocation with type-based call site conversion.
     * Handled by the AOT runtime, not by this stub implementation.
     */
    /*non-public*/ Object invoke(Object... args) {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    /*non-public*/ MethodHandle copyWith(MethodType mt, LambdaForm lf) {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    /*non-public*/ BoundMethodHandle rebind() {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() +
               "(" + (type != null ? type.toString() : "null") + ")";
    }
    
    MemberName internalMemberName() {
        throw new java.lang.UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }
    
    boolean isInvokeSpecial() {
        throw new java.lang.UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }
    
    Class<?> internalCallerClass() {
        throw new java.lang.UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }
    
    String debugString() {
        throw new java.lang.UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }
    
    LambdaForm internalForm() {
        throw new java.lang.UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }
}
