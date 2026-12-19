package jx.net.protocol.tcp;

import jx.net.*;
import jx.zero.*;
import jx.net.protocol.ip.*;
import java.util.*;
import jx.buffer.multithread.MultiThreadList;
import jx.timer.TimerManager;

/*
 * Verwaltet Verbindungen und verteilt Pakete an TCPSockets
 * Autor: Torsten Ehlers
 */


public class TCP implements IPConsumer, Runnable {

    static final boolean debug = false;
    static final boolean verbose = false;

    // Liste aller bestehenden Verbindungen
    private Vector tcpSockets;
    // Liste aller lauschenden Sockets
    private TCPSocket[] tcpServerSockets;

    // Pufferkreislauf  
    private final MultiThreadList usableBufs;
    private final MultiThreadList filledBufs;
    private static final int INITIAL_BUFFER_SIZE = 50;

    NetInit net;
    // the sockets use it for their timeouts
    final TimerManager timerManager;

    /*public TCP(IPProducer lowerProducer, jx.net.NetInit net, final TimerManager timerManager) {
	// bei der IP-Schicht anmelden
	lowerProducer.registerConsumer(this, "TCP");

	this.net = net;
	tcpSockets = new Vector();
	tcpServerSockets = new TCPSocket[65536];
    }*/
    public TCP(IPProducer lowerProducer, jx.net.NetInit net, final TimerManager timerManager ) {
	// bei der IP-Schicht anmelden
	usableBufs = new MultiThreadList();
	for (int i = 0; i < INITIAL_BUFFER_SIZE; i++) {
	    IPData d = new IPDataImpl();
	    d.setMemory(net.getTCPBuffer());
	    usableBufs.appendElement(d);
	}
	filledBufs = new MultiThreadList();

	this.net = net;
	this.timerManager = timerManager;
	tcpSockets = new Vector();
	tcpServerSockets = new TCPSocket[65536];

	lowerProducer.registerConsumer(this, "TCP");

	final CPUManager cpuManager = (CPUManager) InitialNaming.getInitialNaming().lookup("CPUManager");
	CPUState cyclops = cpuManager.createCPUState( new ThreadEntry(){
                @Override
		public void run(){ // check retransmitt
		    cpuManager.setThreadName("CyclicRetransmitCheck");
		    while (true) {
			cpuManager.block();
			for (int i = 0; i < 65536; i++)
			    if (tcpServerSockets[i] != null) {
				try {
				    tcpServerSockets[i].processServerSocket();
				} catch (Throwable t) {
				    Debug.out.println("TCP: check of server socket failed: " + t.getMessage());
				}
			    }
			
			//if (debug) Debug.out.println("check all ClientSockets");
			Enumeration e = tcpSockets.elements();
			TCPSocket comp;
			while (e.hasMoreElements()) {
			    comp = (TCPSocket) e.nextElement();
			    try {
				comp.processClientSocket();
			    } catch (Throwable t) {
				Debug.out.println("TCP: check of socket failed: " + t.getMessage());
			    }
			}
		    }
		}
	    });
	cpuManager.start(cyclops);
	timerManager.unblockInMillisInterval(cyclops, 3000, 3000);

	new Thread(this, "TCP-Dispatcher").start();
    }

    // durchsucht die Liste der bestehenden Verbindungen nach einer passenden
    private TCPSocket findSocket(IPAddress si, IPAddress di, int sp, int dp) {
	Enumeration e = tcpSockets.elements();
	TCPSocket comp;
	
	while (e.hasMoreElements()) {
	    comp = (TCPSocket) e.nextElement();

	    if ((comp.remoteIP.equals(si)) && (comp.localIP.equals(di)) && (comp.remotePort == sp) && (comp.localPort == dp)) {
		return comp;
	    }
	}
	return null;
    }

    public Memory getTCPBuffer1() {
	return net.getTCPBuffer();  
    }

    public jx.net.IPSender getIPSender(IPAddress dest) throws UnknownAddressException {
	return net.getIPSender(dest, IP.PROTO_TCP);  
    }


    // called by sockets to register an existing connection
    // wird von den Sockets aufgerufen, um bestehende Verbindung zu registrieren
    public void registerSocket(TCPSocket s) {
	if (tcpSockets.contains(s)) throw new Error("TCP: Connection already registered");
	tcpSockets.addElement(s);
    }

    public void registerServerSocket(TCPSocket s) {
	if (tcpServerSockets[s.localPort] != null) {
	    if (tcpServerSockets[s.localPort] == s){
		if (debug) Debug.out.println("TCP: This ServerSocket is already registered on port " + s.localPort);
	    } else
		throw new Error("TCP: Port " + s.localPort + " already in use");
	} else {
	    tcpServerSockets[s.localPort] = s;
	    if (debug) Debug.out.println("TCP: ServerSocket registered on port " + s.localPort);
	}
    }


    /**
     * The network has changed. The servers listen on the new address, and connections with another
     * address end, because the peers can not reach it any more.
     */
    public void changeLocalAddress(IPAddress address) {
	for (int i = 0; i < tcpServerSockets.length; i++) {
	    if (tcpServerSockets[i] != null) tcpServerSockets[i].changeLocalAddress(address);
	}
	Enumeration e = tcpSockets.elements();
	while (e.hasMoreElements()) {
	    TCPSocket s = (TCPSocket) e.nextElement();
	    if (!s.localIP.equals(address)) s.setSocketState(TCPSocket.CLOSED);
	}
    }

    public void unregisterSocket(TCPSocket s) {
	if (!tcpSockets.contains(s)) { Debug.out.println("TCP: connection not registered"); return;}
	tcpSockets.removeElement(s);
	if (debug) Debug.out.println("TCP: Socket unregistered on port " + s.localPort);
    }

    public void unregisterServerSocket(TCPSocket s) {
	if (tcpServerSockets[s.localPort] == null) throw new Error("TCP: Port " + s.localPort + " not in use");
	tcpServerSockets[s.localPort] = null;
	if (debug) Debug.out.println("TCP: ServerSocket unregistered on port " + s.localPort);
    }
		       
    // called by IP when a TCP packet arrives
    // wird von IP aufgerufen, wenn TCP-Paket ankommt
    @Override
    public Memory processIP(IPData data) {
	// TCPFormat adds the length of the Ethernet and IP headers itself.
	// The size was set by IP; the frame can be longer (padding, checksum).
	data.setOffset(0);

	/* get free buffer */
	if (debug) Debug.out.println("IP packet received");
	IPData d = (IPData)usableBufs.nonblockingUndockFirstElement();
	if (d == null) {
	    Debug.out.println("jx.net.tcp: no buffer available, must drop a packet!");
	    d = (IPData) filledBufs.nonblockingUndockFirstElement();
	    if (d == null) throw new Error("where are my buffers gone?");
	}
	/* return mem of buffer and store received mem */
 	Memory ret = d.getMemory();
        /*for(int i = 0; i < 40; i++){
            Debug.out.println(data.mem.get8(i+0x22));
        }*/
	//ret = ret.revoke();
	filledBufs.appendElement(data);
	if (debug){
	    if (ret == null)
		throw new Error ("ret == null");
        }
    	return ret;
    }

    @Override
    public void run() {
	while (true) {
	    // wait for packets
	    if (debug) Debug.out.println("Blocked on input queue (sz:#" + filledBufs.size() + ")");
	    IPData data = (IPData)filledBufs.undockFirstElement();
	    if (data == null) continue;  // spurious wakeup
	    if (debug) Debug.out.println("\nBlock on input queue released");

	    // This thread serves all connections, it must survive a bad packet
	    try {
		data = dispatch(data);
	    } catch (Throwable t) {
		Debug.out.println("TCP: packet dropped: " + t.getMessage());
	    }

	    usableBufs.appendElement(data);
	}
    }
    
    private IPData dispatch(IPData data){
	    IPAddress sourceIP = data.getSourceAddress();
	    IPAddress destinationIP = data.getDestinationAddress();
	    TCPFormat tcpPacket = new TCPFormat(data, sourceIP, destinationIP);
	    int tcpSourcePort = tcpPacket.getSourcePort();
	    int tcpDestinationPort = tcpPacket.getDestinationPort();
	    TCPSocket sock;
	    
	    if (debug){
		Debug.out.println("TCP-Packet received from " +  sourceIP + ":" + tcpSourcePort +  " to " + destinationIP + ":" + tcpDestinationPort+" Flags:"+tcpPacket.Flags2String());
		byte[] dt = tcpPacket.getData();
		Debug.out.print("Data: ");
		if (dt.length == 0) Debug.out.print("none");
		else for (int i = 0; i< dt.length; i++) Debug.out.print((char)dt[i]);
		Debug.out.println("");
	    }
	    if (verbose)
		tcpPacket.dump();
	    if (!tcpPacket.isChecksumValid()) {
		tcpPacket.dump();
		Debug.out.println("TCP-Packet dropped due to invalid checksum");
		return data;
	    }
	    // Does the package belong to an existing connection? 
	    if ((sock = findSocket(sourceIP, destinationIP, tcpSourcePort, tcpDestinationPort)) != null) {
		if (debug) Debug.out.println("TCP: dispatched to socket");
		IPData d = new IPDataImpl();
		d.setMemory(sock.processTCP(data));
		return d;
	    }
	    
	    // does not belong to connection. SYN to a port, which is listened to? or ACK (3rd part of the handshake!)
	    if (((sock = tcpServerSockets[tcpDestinationPort]) != null)  && (destinationIP.equals(sock.localIP))) {
		if (debug) Debug.out.println("TCP: dispatched to serversocket");
		IPData d = new IPDataImpl();
		d.setMemory(sock.processTCPServer(data));
		return d;
	    }

	    /* Package invalid, return RST Appropriate method is still missing */
	    // Usually a late packet of a connection that is closed already
	    if (debug) {
		Debug.out.println("SYN: " + tcpPacket.isSYNFlagSet());
		Debug.out.println("Port: " + tcpDestinationPort + " Socket: " + tcpServerSockets[tcpDestinationPort]);
		if  (tcpServerSockets[tcpDestinationPort] != null) 
		    Debug.out.println("IP " + destinationIP + "localIP of Socket: " + tcpServerSockets[tcpDestinationPort].localIP);
		Debug.out.println("TCP: unknown packet");
	    }
	    return data;
    }
}
