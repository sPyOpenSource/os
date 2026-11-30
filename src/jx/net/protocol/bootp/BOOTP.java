package jx.net.protocol.bootp;

import jx.zero.*;
import jx.net.IPAddress;
import jx.net.IPv4Address;
import jx.net.NetInit;
import jx.net.UDPSender;
import jx.net.UDPReceiver;
import jx.net.UDPData;

public class BOOTP  {
    MemoryManager memMgr;
    CPUManager cpuManager;
    int xid = 1;

    final static int CLIENT_PORT = 68;
    protected final static int SERVER_PORT = 67;
    byte myHWaddr[];

    UDPSender sender;
    UDPReceiver receiver;
    Memory buf;
    int event_snd,event_rec;
    protected NetInit net;
 
    public BOOTP(NetInit net, byte[] hwaddr) {
	this.myHWaddr = hwaddr;
	memMgr = (MemoryManager) InitialNaming.getInitialNaming().lookup("MemoryManager");
	cpuManager = (CPUManager) InitialNaming.getInitialNaming().lookup("CPUManager");
	event_snd = cpuManager.createNewEvent("BOOTPsnd");
	event_rec = cpuManager.createNewEvent("BOOTPrec");
 	this.net = net;
    }      
  
    public IPAddress sendRequest() {
        UDPData udp = null;
        sender = net.getUDPSender(CLIENT_PORT, new IPv4Address(255,255,255,255), SERVER_PORT);
        receiver = net.getUDPReceiver(CLIENT_PORT, new Memory[] { 
                        net.getUDPBuffer(BOOTPFormat.requiresSpace()), net.getUDPBuffer(BOOTPFormat.requiresSpace()), net.getUDPBuffer(BOOTPFormat.requiresSpace()), net.getUDPBuffer(BOOTPFormat.requiresSpace())});
        buf = net.getUDPBuffer(BOOTPFormat.requiresSpace());
        if (sender == null) {
          Debug.out.println("DHCP: no UDP sender (ARP lookup failed for broadcast)");
          return null;
        }
        if (receiver == null) {
          Debug.out.println("DHCP: no UDP receiver");
          return null;
        }
        BOOTPFormat bootp = new BOOTPFormat(buf);
        try {
	  bootp.insertOp(BOOTPFormat.REQUEST);
	  bootp.insertHtype((byte)1);
	  bootp.insertHlen((byte)6); // ether address size
	  bootp.insertXid(xid++);
	  bootp.insertHwaddr(myHWaddr);
	  // DHCP extensions: magic cookie + DHCPDISCOVER message type
	  bootp.insertMagicCookie();
	  bootp.insertMessageType(BOOTPFormat.DHCP_DISCOVER);
	  } catch (Exception e) {
	      Debug.out.println("DHCP: error building request: " + e);
	      return null;
	  }
	  Debug.out.println("SENDING DHCP DISCOVER...");
	  cpuManager.recordEvent(event_snd);
	  
	  try {
	      buf = sender.send(buf);
	  } catch (Exception e) {
	      Debug.out.println("DHCP: error sending request: " + e);
	      return null;
	  }
	  Memory bufx = buf;//.revoke();
	  //cpuManager.dump("UDP.send returned:", buf);
	  if (bufx == null) {
	      Debug.out.println("DHCP: sender returned null buffer");
	      return null;
	  }
	  try {
	      udp = receiver.receive(bufx, 200);
	  } catch (Exception e) {
	      Debug.out.println("DHCP: error receiving reply: " + e);
	      return null;
	  }
	  if (udp == null) {
	      Debug.out.println("DHCP: timeout waiting for reply");
	      return null;
	  }
	  cpuManager.recordEvent(event_rec);
	  if (udp == null) { Debug.out.println("Timeout waiting for DHCP reply"); return null; }
        // UDPReceiver.receive() copies data into bufx but returns an empty UDPDataImpl.
        // Use bufx directly which contains the received packet data.
        BOOTPFormat b;
        try {
	  b = new BOOTPFormat(bufx);
        } catch (Exception e) {
	  Debug.out.println("DHCP: error parsing reply: " + e);
	  return null;
        }
        // Verify this is a DHCP OFFER for our transaction
        if (b.getOpcode() != BOOTPFormat.REPLY) {
          Debug.out.println("DHCP: not a reply (op=" + b.getOpcode() + ")");
          return null;
        }
        if (b.getTransactionID() != xid - 1) {
          Debug.out.println("DHCP: xid mismatch (got " + b.getTransactionID() + ", expected " + (xid - 1) + ")");
          return null;
        }
        byte msgType = b.getMessageType();
        if (msgType != BOOTPFormat.DHCP_OFFER) {
          Debug.out.println("DHCP: not an offer (type=" + msgType + ")");
          return null;
        }
        Debug.out.println("DHCP: got offer, yiaddr=" + b.getYiaddr());
        return b.getYiaddr();
    }

    public IPAddress sendRequest1() {
      Memory rbuf2 = null;
      UDPData udp = null;
      sender = net.getUDPSender(CLIENT_PORT, new IPv4Address(255, 255, 255, 255), SERVER_PORT);
      receiver = net.getUDPReceiver(CLIENT_PORT, new Memory[] { 
              net.getUDPBuffer(), net.getUDPBuffer(), net.getUDPBuffer(), net.getUDPBuffer()});
      buf = net.getUDPBuffer();
      if (sender == null) {
          Debug.out.println("DHCP: no UDP sender (ARP lookup failed for broadcast)");
          return null;
      }
      if (receiver == null) {
          Debug.out.println("DHCP: no UDP receiver");
          return null;
      }
      BOOTPFormat bootp = new BOOTPFormat(buf, 14 + 20 + 8);
      bootp.insertOp(BOOTPFormat.REQUEST);
      bootp.insertHtype((byte)1);
      bootp.insertHlen((byte)6);
      bootp.insertXid(xid++);
      bootp.insertHwaddr(myHWaddr);
      bootp.insertMagicCookie();
      bootp.insertMessageType(BOOTPFormat.DHCP_DISCOVER);
      Debug.out.println("SENDING1 BOOTP REQUEST...");
      cpuManager.recordEvent(event_snd);
      
      buf = sender.send1(buf, 14 + 20 + 8, BOOTPFormat.requiresSpace());
      if (buf == null) {
          Debug.out.println("DHCP: sender returned null buffer");
          return null;
      }
      Memory bufx = buf;
      udp = receiver.receive(bufx, 200);
      cpuManager.recordEvent(event_rec);

      if (udp == null) {
          Debug.out.println("Timout waiting for bootp reply");
          return null;
      }
      BOOTPFormat b = new BOOTPFormat(bufx);
      if (b.getOpcode() != BOOTPFormat.REPLY) {
          Debug.out.println("DHCP: not a reply (op=" + b.getOpcode() + ")");
          return null;
      }
      if (b.getTransactionID() != xid - 1) {
          Debug.out.println("DHCP: xid mismatch (got " + b.getTransactionID() + ", expected " + (xid - 1) + ")");
          return null;
      }
      byte msgType = b.getMessageType();
      if (msgType != BOOTPFormat.DHCP_OFFER) {
          Debug.out.println("DHCP: not an offer (type=" + msgType + ")");
          return null;
      }
      Debug.out.println("DHCP: got offer, yiaddr=" + b.getYiaddr());
      return b.getYiaddr();
    }
}
