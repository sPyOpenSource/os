package java.lang.reflect;

public final class Array {
	private Array() {}
	public static Object newInstance(Class componentType, int length)
	    throws NegativeArraySizeException {
	    if (length < 0)
	        throw new NegativeArraySizeException();
	    // Allocate a new array of the requested length.  Primitive component
	    // types are recognized by name; object arrays (the common case used by
	    // java.util.Arrays.copyOf and java.util.ArrayList) are allocated as
	    // Object[].  A null componentType (for example when the component
	    // class could not be resolved) is treated as Object to keep the
	    // caller working instead of terminating the VM.
	    if (componentType == null)
	        return new Object[length];
	    String typeName = componentType.getName();
	    if ("boolean".equals(typeName)) return new boolean[length];
	    if ("byte".equals(typeName))    return new byte[length];
	    if ("char".equals(typeName))    return new char[length];
	    if ("short".equals(typeName))   return new short[length];
	    if ("int".equals(typeName))     return new int[length];
	    if ("long".equals(typeName))    return new long[length];
	    if ("float".equals(typeName))   return new float[length];
	    if ("double".equals(typeName))  return new double[length];
	    return new Object[length];
	}
        public static int getLength(Object array) {
        if (array instanceof Object[]) {
            return ((Object[]) array).length;
        } else if (array instanceof boolean[]) {
            return ((boolean[]) array).length;
        } else if (array instanceof byte[]) {
            return ((byte[]) array).length;
        } else if (array instanceof char[]) {
            return ((char[]) array).length;
        } else if (array instanceof double[]) {
            return ((double[]) array).length;
        } else if (array instanceof float[]) {
            return ((float[]) array).length;
        } else if (array instanceof int[]) {
            return ((int[]) array).length;
        } else if (array instanceof long[]) {
            return ((long[]) array).length;
        } else if (array instanceof short[]) {
            return ((short[]) array).length;
        }
        //throw badArray(array);
        return 0;
      }
}
