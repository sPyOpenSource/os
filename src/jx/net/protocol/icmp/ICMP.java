package jx.net.protocol.icmp;

import jx.zero.*;

import jx.fs.buffer.separator.MemoryConsumer;
import jx.net.IPConsumer;
import jx.net.IPAddress;
import jx.net.IPData;
import jx.net.IPSender;
import jx.net.NetInit;
import jx.net.PacketsProducer;
import jx.net.PacketsConsumer;
import jx.net.protocol.ip.IP;
import jx.net.protocol.arp.ARP;

public class ICMP implements MemoryConsumer, IPConsumer {
   
    private final PacketsConsumer lowerConsumer;
    private final PacketsProducer lowerProducer;
    private IP ipLayer;
    NetInit net;
    IPSender sender;
    IPAddress senderDst;
    IPData data;
    static final boolean dumpAll = false; // switch on to see all icmp frames

    private static final int TYPE_ECHO = 8;
    private static final int TYPE_ECHO_REPLY = 0;
    private static final int TYPE_DEST_UNREACHABLE = 3;
    private static final int TYPE_TIME_EXCEEDED = 11;

    public ICMP(PacketsConsumer lowerConsumer, PacketsProducer lowerProducer, NetInit net) {
        this.net = net;
   	this.lowerProducer = lowerProducer;
	this.lowerConsumer = lowerConsumer; 
	// NOTE: Do NOT register with lowerProducer here unless it is the IP layer.
	// ICMP runs on top of IP (protocol 1), not directly on Ethernet.
	// Registration with IP happens via ip.registerConsumer(icmp, "ICMP") in NetInit.
    }

    public boolean register(Object ip) {
	if (ipLayer != null)
	    return false;
	ipLayer = (IP)ip;
        //PacketsConsumer lowerConsumer = ipLayer.getTransmitter(lowerConsumer, dst, TYPE_ECHO);
	return true;
    }
    
    @Override
    public Memory processMemory(Memory buf) {
	// data may be null if processMemory is called directly without processIP() first.
	// In normal operation, IP.dispatch calls processIP() which sets this.data first.
	if (data == null) {
	    Debug.out.println("ICMP.processMemory called without data (not via IP layer)");
	    return buf;
	}
	Debug.out.println("ICMP packet received: offset=");
        ICMPFormat icmp = new ICMPFormat(buf, data.getOffset());
	int type = icmp.getType();
	int code = icmp.getCode();
	int checksum = icmp.getChecksum();
	Debug.out.println("ICMP type: " + type + ", code=" + code + ", checksum=" + checksum);
	switch (type) {
	    case TYPE_ECHO:
		Debug.out.println("  ICMP ECHO REQUEST received. (ping)");
                int id = icmp.getIdentifier();
                int seq = icmp.getSequenceNumber();
                icmp.insertType((byte) TYPE_ECHO_REPLY);
                icmp.setIdentifier(id);
                icmp.setSequenceNumber(seq);
                // ICMP checksum must cover header + data payload.
                // Compute ICMP message length from IP total length field:
                // IP header starts 20 bytes before ICMP header; total length
                // is at offset 2 within IP header => position data.getOffset()-18.
                int ipTotalLen = ((buf.get8(data.getOffset() - 18) & 0xFF) << 8)
                               |  (buf.get8(data.getOffset() - 17) & 0xFF);
                int icmpMsgLen = ipTotalLen - 20; // subtract IP header (20 bytes)
                icmp.CalculateChecksum(icmpMsgLen);
                // Use original buffer which has 34 bytes leading space (14 Ether + 20 IP)
                try {
                    IPAddress dst = data.getSourceAddress();
                    // Reuse the sender: getIPSender() triggers an ARP lookup
                    // and allocates transmitter objects on every call.
                    if (sender == null || senderDst == null ||
                        !java.util.Arrays.equals(senderDst.getBytes(), dst.getBytes())) {
                        sender = net.getIPSender(dst, IP.PROTO_ICMP);
                        senderDst = dst;
                    }
                    sender.send(buf, data.getOffset(), icmpMsgLen);
                } catch (Exception ex) {
                    ARP arp = (ARP)ipLayer.getAddressResolution();
                    if (arp != null) {
                        arp.queuePacket(data.getSourceAddress().getBytes(), buf);
                    }
                }
		break;
	    case TYPE_ECHO_REPLY:
		Debug.out.println("  ICMP ECHO REPLY received.");
		break;
	    case TYPE_DEST_UNREACHABLE:
		Debug.out.println("  ICMP DESTINATION UNREACHABLE received.");
		break;
	    case TYPE_TIME_EXCEEDED:
		Debug.out.println("  ICMP TIME EXCEEDED received.");
		break;
	    default:
		Debug.out.println("  ICMP type " + type + " not handled.");
		break;
	}
	return buf;
    }

    @Override
    public Memory processIP(IPData data) {
        this.data = data;
        return processMemory(data.getMemory());
    }
    
}
