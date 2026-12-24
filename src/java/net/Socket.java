package java.net;

import jx.zero.*;
import java.io.OutputStream;
import java.io.InputStream;
import java.io.IOException;

import jx.net.IPAddress;
import jx.net.IPv4Address;
import jx.net.TCPSocket;
import jx.net.NetInit;
import jx.net.UnknownAddressException;
import jx.net.TCPInputStream;
import jx.net.TCPOutputStream;

public class Socket {
    private static final int INITIAL_BUFFER_SIZE = 5;
    private static final int FIRST_LOCAL_PORT = 49152;
    private static final int LOCAL_PORTS = 16000;
    /** The local port of the next connection: not the remote one, which a server here may use */
    private static int nextLocalPort = -1;

    private IPAddress remoteAddress;
    private int remotePort;

    private NetInit net;
    private TCPSocket tcpSocket;

    private TCPInputStream inputStream;
    private TCPOutputStream outputStream;
    
    public Socket(TCPSocket tcpSocket) {
	this.tcpSocket = tcpSocket;
	inputStream = new TCPInputStream(tcpSocket);
	outputStream = new TCPOutputStream(tcpSocket);
    }

    public Socket(String host, int remotePort) throws Exception {
	this(address(host), remotePort);
    }

    /** A dotted address as it is, a name through the name servers of the network, localhost as the own address */
    private static IPAddress address(String host) throws UnknownHostException {
        boolean dotted = host.length() > 0;
        for (int i = 0; i < host.length(); i++) {
            final char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) {
                dotted = false;
            }
        }
        if (dotted && !host.startsWith("127.")) {
            return new IPv4Address(host);
        }
        // Names, and 127.x.x.x, which the system gives this host's own address for
        final NetInit net = (NetInit) LookupHelper.waitUntilPortalAvailable(InitialNaming.getInitialNaming(), "NET");
        final IPAddress address = net.resolve(host);
        if (address == null) {
            throw new UnknownHostException(host);
        }
        return address;
    }

    private static int localPort() {
        if (nextLocalPort < 0) {
            // Another start in each domain, so that domains seldom take the same port
            final Clock clock = (Clock) InitialNaming.getInitialNaming().lookup("Clock");
            final int t = clock == null ? 0 : clock.getTimeInMillis();
            nextLocalPort = FIRST_LOCAL_PORT + ((t & 0x7fffffff) % LOCAL_PORTS);
        }
        final int port = nextLocalPort;
        nextLocalPort = FIRST_LOCAL_PORT + ((port + 1 - FIRST_LOCAL_PORT) % LOCAL_PORTS);
        return port;
    }

    public Socket(IPAddress remoteAddress, int remotePort) throws Exception {
	this.remoteAddress = remoteAddress;
	this.remotePort = remotePort;

	net = (NetInit) LookupHelper.waitUntilPortalAvailable(InitialNaming.getInitialNaming(), "NET");
	
	Memory[] bufs = new Memory[INITIAL_BUFFER_SIZE];
	for (int i = 0; i < bufs.length; i++)
	    bufs[i] = net.getTCPBuffer();

	tcpSocket = net.getTCPSocket(localPort(), net.getLocalAddress(), bufs);
	try {
	    tcpSocket.open(remoteAddress, remotePort);
	} catch (UnknownAddressException e) {
	    Debug.out.println("Socket: TCPSocket reported invalid IPAddress");
	    throw new Error("");
	} catch (Exception e) {
	    Debug.out.println("Socket: TCPSocket reported IOException " + e.getMessage());
	    throw e;
	}
	
	inputStream = new TCPInputStream(tcpSocket);
	outputStream = new TCPOutputStream(tcpSocket);
    }
    
    public OutputStream getOutputStream() {
	return outputStream;
    }

    public InputStream getInputStream() {
	return inputStream;
    }

    public IPAddress getRemoteAddress() {
	return remoteAddress;
    }
    
    public int getRemotePort() {
	return remotePort;
    }

    public void close() throws IOException {
	tcpSocket.close();
    }

    /**
     * The longest time that a read waits for data, in milliseconds; 0: for ever. Other than in
     * Java, the connection ends then: the read returns -1. It is checked every few seconds.
     */
    public void setSoTimeout(int timeout)   throws SocketException {
	tcpSocket.setReadTimeout(timeout);
    }
}
