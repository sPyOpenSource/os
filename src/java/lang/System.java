package java.lang;

import jx.zero.InitialNaming;
import jx.zero.Clock;
import jx.zero.VMSupport;
import jx.zero.DomainManager;

import java.io.InputStream;
import java.io.PrintStream;

// DEBUG
import java.util.Properties;
import jx.zero.debug.DebugChannel;
import jx.zero.debug.DebugOutputStream;

//class Properties{}

public class System {
    public static InputStream in = null;//new DebugInputStream(debugChannel);
    public static PrintStream out = new PrintStream(new DebugOutputStream((DebugChannel) InitialNaming.getInitialNaming().lookup("DebugChannel0")));
    public static PrintStream err = out;
    
    /*public static InputStream in = null;
    public static PrintStream out = null;
    public static PrintStream err = null;*/

    private static Properties properties = null;
    private static final boolean usePlugin = false;

    private static final Clock clock = (Clock)InitialNaming.getInitialNaming().lookup("Clock");
    //    private static long correct;

    /**
      Copies an array from the specified source array, beginning at the specified position,
      to the specified position of the destination array.
     * @param src
     * @param srcOffset
     * @param dst
     * @param dstOffset
     * @param count
     * @throws ArrayIndexOutOfBoundsException if a range is outside its array; nothing is copied then
    */

    public static void arraycopy(Object src, int srcOffset, Object dst, int dstOffset, int count) {	
	/* see jx/compiler/plugin/VMSupport.java for implementation details */
	if (usePlugin) {
	    if( src == dst && dstOffset > srcOffset ){
		if (src instanceof byte[] && dst instanceof byte[]) {
		    VMSupport.arraycopy_byte_left((byte[])src, srcOffset, (byte[])dst, dstOffset, count);
		} else if (src instanceof char[] && dst instanceof char[]) {
		    VMSupport.arraycopy_char_left((char[])src, srcOffset, (char[])dst, dstOffset, count);
		} else {
		    VMSupport.arraycopy_left((Object[])src, srcOffset, (Object[])dst, dstOffset, count);
		}
	    } else {
		if (src instanceof byte[] && dst instanceof byte[]) {
		    VMSupport.arraycopy_byte_right((byte[])src, srcOffset, (byte[])dst, dstOffset, count);
		} else if (src instanceof char[] && dst instanceof char[]) {
		    VMSupport.arraycopy_char_right((char[])src, srcOffset, (char[])dst, dstOffset, count);
		} else {
		    VMSupport.arraycopy_right((Object[])src, srcOffset, (Object[])dst, dstOffset, count);
		}
	    }
	} else {
	    if (copy64(src, srcOffset, dst, dstOffset, count)) return;
	    if( src == dst && dstOffset > srcOffset ){
		if (src instanceof byte[] && dst instanceof byte[]) {
		    byte []s = (byte[])src;
		    byte []d = (byte[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    srcOffset += count;
		    dstOffset += count;
		    for(int i = 0; i < count; ++i)		    
			d[--dstOffset] = s[--srcOffset];
		} else if (src instanceof char[] && dst instanceof char[]) {
		    char []s = (char[])src;
		    char []d = (char[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    srcOffset += count;
		    dstOffset += count;
		    for(int i = 0; i < count; ++i)	    
			d[--dstOffset] = s[--srcOffset];
		} else if (src instanceof int[] && dst instanceof int[]) {
		    int []s = (int[])src;
		    int []d = (int[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    srcOffset += count;
		    dstOffset += count;
		    for(int i = 0; i < count; ++i)		    
			d[--dstOffset] = s[--srcOffset];
		} else {
		    Object []s = (Object[])src;
		    Object []d = (Object[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    srcOffset += count;
		    dstOffset += count;
		    for(int i = 0; i < count; ++i) d[--dstOffset] = s[--srcOffset];
		}
	    } else {
		if (src instanceof byte[] && dst instanceof byte[]) {
		    byte []s = (byte[])src;
		    byte []d = (byte[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    for(int i = 0; i < count; i++)		    
			d[dstOffset+i] = s[srcOffset+i];
		} else if (src instanceof char[] && dst instanceof char[]) {
		    char []s = (char[])src;
		    char []d = (char[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    for(int i = 0; i < count; i++)		    
			d[dstOffset + i] = s[srcOffset + i];
		} else if (src instanceof int[] && dst instanceof int[]) {
		    int []s = (int[])src;
		    int []d = (int[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    for(int i = 0; i < count; i++)		    
			d[dstOffset+i] = s[srcOffset+i];
		} else {
		    //dout.println("arraycopyOBJ: src="+src.getClass().getName() + " dst="+dst.getClass().getName());
		    /*if (src.getClass().getName().equals("[[B") && dst.getClass().getName().equals("[B")) {
			//dout.println(" hash: "+ Integer.toHexString(src.hashCode()));
			throw new Error("CAST");
		    }*/
		    Object []s = (Object[])src;
		    Object []d = (Object[])dst;
		    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
		    for(int i = 0; i < count; i++)		    
			d[dstOffset + i] = (Object)s[srcOffset + i];
		}
	    }
	}
    }

    /**
     * Copies long[] and double[], which are no Object[]; backwards when the
     * target overlaps the end of the source.
     * @return false if the arrays are of another type
     */
    private static boolean copy64(Object src, int srcOffset, Object dst, int dstOffset, int count) {
	boolean backwards = src == dst && dstOffset > srcOffset;
	if (src instanceof long[] && dst instanceof long[]) {
	    long []s = (long[])src;
	    long []d = (long[])dst;
	    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
	    if (backwards) for (int i = count - 1; i >= 0; i--) d[dstOffset + i] = s[srcOffset + i];
	    else for (int i = 0; i < count; i++) d[dstOffset + i] = s[srcOffset + i];
	    return true;
	}
	if (src instanceof double[] && dst instanceof double[]) {
	    double []s = (double[])src;
	    double []d = (double[])dst;
	    checkCopyRange(srcOffset, s.length, dstOffset, d.length, count);
	    if (backwards) for (int i = count - 1; i >= 0; i--) d[dstOffset + i] = s[srcOffset + i];
	    else for (int i = 0; i < count; i++) d[dstOffset + i] = s[srcOffset + i];
	    return true;
	}
	return false;
    }

    /** Check before the first element is written. No sum of offset and count: it could overflow. */
    private static void checkCopyRange(int srcOffset, int srcLength, int dstOffset, int dstLength, int count) {
	if (srcOffset < 0 || dstOffset < 0 || count < 0
	    || srcOffset > srcLength - count || dstOffset > dstLength - count)
	    throw new ArrayIndexOutOfBoundsException("arraycopy: source " + srcOffset + " of " + srcLength
		+ ", destination " + dstOffset + " of " + dstLength + ", count " + count);
    }

    /*
    public static void arraycopy(char[] src, int srcOffset, char[] dst, int dstOffset, int count) {
       if( src == dst && dstOffset > srcOffset ){   // beware of overlapping self-copy 
	  srcOffset += count;
	  dstOffset += count;
	  for(int i=0; i<count; i++)
	    dst[--dstOffset] = src[--srcOffset];
       } 
       else 
	 for(int i=0; i<count; i++)
	   dst[dstOffset+i] = src[srcOffset+i];
    }
    */

    public static void setProperties(Properties props) {
	properties = props;
    }

    public static Properties getProperties() { 
	return properties;
    }

    public static String getProperty(String key)
    {
	setDefaultProperties(); // Hack
	return properties.getProperty(key);
    }

    public static String getProperty(String key, String def)
    {
	setDefaultProperties(); // Hack
	String value = properties.getProperty(key);
	if (value == null) return def;
	return value;
    }

    /*
    public static SecurityManager getSecurityManager()
    {
	return null;
    }

    public static void setSecurityManager(SecurityManager s)
    {
    }
    */

    public static long currentTimeMillis() { 
	int ticks = clock.getTimeInMillis();
	return ticks;
    }

    public static void exit(int status) {
	DomainManager domainManager = (DomainManager) InitialNaming.getInitialNaming().lookup("DomainManager");
	domainManager.terminateCaller();
    }

    public static void gc()
    {
    }

    public static void load(String filename)
    {
    }

    public static void loadLibrary(String libname)
    {
    }

    public static int identityHashCode(Object obj) { 
	return 42; // not the best choice for hashing but nevertheless correct
	//throw new Error("NOT IMPLEMENTED");
    }

    private static void setDefaultProperties() {
	if (properties == null) {
	    properties = new Properties();

	    properties.put("java.version","0.9"); // Java Runtime Environment version
	    properties.put("java.vendor","FAU Erlangen IMMD 4"); // Java Runtime Environment vendor
	    properties.put("java.vendor.url","http://www4.informatik.uni-erlangen.de"); // Java vendor.url
	    properties.put("java.home",""); // Java installation directory  
	    properties.put("java.vm.specification.version","0.9"); //  Java Virtual Machine specification version
	    properties.put("java.vm.specification.vendor","FAU Erlangen IMMD 4"); // Java Virtual Machine specification vendor
	    properties.put("java.vm.specification.name","JXOS");  // Java Virtual Machine specification name
	    properties.put("java.vm.version","0.9");//  Java Virtual Machine implementation version
	    properties.put("java.vm.vendor","FAU Erlangen IMMD4"); //Java Virtual Machine implementation vendor  
	    properties.put("java.vm.name","JXOS"); //  Java Virtual Machine implementation name
	    properties.put("java.specification.version","0.9"); // Java Runtime Environment specification version  
	    properties.put("java.specification.vendor","FAU Erlangen IMMD4"); //  Java Runtime Environment specification vendor 
	    properties.put("java.specification.name","JXOS");// Java Runtime Environment specification name  
	    properties.put("java.class.version","0.9"); // Java class format version number
	    properties.put("java.class.path","");// Java class path  
	    properties.put("java.ext.dirs",""); //  Path of extension directory or directories

	    properties.put("os.name","JXOS"); // Operating system name  
	    properties.put("os.arch","i586"); // Operating system architecture  
	    properties.put("os.version","0.01"); // Operating system version  

	    properties.put("file.separator","/"); // File separator ("/" on UNIX) 
	    properties.put("path.separator",":"); //  Path separator (":" on UNIX)
	    properties.put("line.separator","\n"); 
	    
	    properties.put("user.name","golm");
	    properties.put("user.home","Martensstrasse 3"); // User's home directory  	    
	    properties.put("user.dir","/"); //  User's current working directory
	}
    }

    public static SecurityManager getSecurityManager() {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    public static long nanoTime() {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }
}
