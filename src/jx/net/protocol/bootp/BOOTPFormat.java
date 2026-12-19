package jx.net.protocol.bootp;

import java.util.logging.Level;
import java.util.logging.Logger;
import jx.zero.*;
import jx.zero.debug.*;

import jx.net.format.Format;
import jx.net.IPAddress;
import metaxa.os.devices.net.EthernetAdress;
import metaxa.os.devices.net.WrongEthernetAdressFormat;

/**
  * Write BOOTP header data according to the BOOTP format in the buffer.
  * RFC951 basic protocol
  * RFC1048 vendor information
  *
  */
public class BOOTPFormat extends Format {
    /**
     * Size of the BOOTP header (236 bytes)
     */
    public static final int SIZE = 236;
    public static final byte REQUEST = 1;
    public static final byte REPLY = 2;
    
    public BOOTPFormat(Memory buf, int offset) { 
        super(buf, offset);
    }
    
    public BOOTPFormat(Memory buf) { 
        super(buf, 14 + 20 + 8);
    }

    public BOOTPFormat(byte REQUEST, int transactionID, int secsElapsed, IPAddress clientIPAddress, EthernetAdress clientHwAddress, Memory buf) {
        super(buf);
        //Debug.out.println("request: " + REQUEST);
        insertHtype((byte)clientHwAddress.getType());
        insertHlen((byte)6);
        insertCiaddr(clientIPAddress.getAddress());
        insertHwaddr(clientHwAddress.get_Addr());
        //Debug.out.print("client address: ");
	//Dump.xdump(clientHwAddress.get_Addr(), 6);
        insertXid(transactionID);
        insertOp(REQUEST);
    }
  
    public void insertOp(byte op) {  
        writeByte(0, op);
    }
    
    public void insertHtype(byte htype){
        writeByte(1, htype);  
    }
    
    public void insertHlen(byte hlen){
        writeByte(2, hlen);  
    }
    
    public void insertHops(byte hops){
        writeByte(3, hops);  
    }
    
    public void insertXid(int xid){
        writeInt(4, xid);  
    }
    
    public void insertSecs(short secs){
        writeShort(8, secs);  
    }
    
    // 2 bytes unused
    public void insertCiaddr(int ciaddr){
        writeInt(12, ciaddr);  
    }
    
    public void insertYiaddr(int yiaddr){
        writeInt(16, yiaddr);  
    }
    
    public void insertSiaddr(int siaddr){
        writeInt(20, siaddr);  
    }
    
    public void insertGiaddr(int giaddr){
        writeInt(24, giaddr);  
    }
    
    public void insertHwaddr(byte[] hwaddr /* 16 bytes */){
        writeBytes(28, hwaddr);
    }
    
    public void insertSname(byte[] sname /* 64 bytes */){
        writeBytes(44, sname);
    }
    
    public void insertFile(byte[] file /* 128 bytes */){
        writeBytes(108, file);
    }
    
    public void insertVend(byte[] vend /* 64 bytes */){
        writeBytes(236, vend);
    }

    /**
     * Gets the opcode
     * @return 
     */
    public int getOpcode() {
        return readByte(0);
    }
    
    /**
     * Gets the transaction ID
     * @return 
     */
    public int getTransactionID() {
        return readInt(4);
    }
    
    public IPAddress getYiaddr() {
        return readAddress(16);
    }
  
    public IPAddress getClientIPAddress(){
        return readAddress(12);
    }
  
    /**
     * Gets the server IP address
     * @return 
     */
    public IPAddress getServerIPAddress() {
        return readAddress(20);
    }
    
    public IPAddress getGatewayIPAddress() {
        return readAddress(24);
    }
    
    /**
     * Gets the client hardware address
     * @return 
     */
    public EthernetAdress getClientHwAddress() {
        final byte[] addr = new byte[6];
        for (int i = 0; i < addr.length; i++) {
            addr[i] = (byte) readByte(28 + i);
        }
        try {
            return new EthernetAdress(addr);
        } catch (WrongEthernetAdressFormat ex) {
            //Logger.getLogger(BOOTPFormat.class.getName()).log(Level.SEVERE, null, ex);
            return null;
        }
    }
    
    @Override
    public int length() { 
        return requiresSpace(); 
    }
    
    public void dump() {
	Debug.out.println("BOOTP-Packet:");
	Dump.xdump1(buf, offset, 48);
    }

    public static int requiresSpace() { 
        return 300;
    }

    // ---- DHCP extensions (RFC 2131 / 2132) ----
    // DHCP magic cookie: 99, 130, 83, 99 (0x63825363)
    public static final int DHCP_MAGIC_COOKIE = 0x63825363;

    // DHCP option codes (RFC 2132)
    public static final int DHCP_OPT_PAD = 0;
    public static final int DHCP_OPT_SUBNET_MASK = 1;
    public static final int DHCP_OPT_ROUTER = 3;
    public static final int DHCP_OPT_DNS = 6;
    public static final int DHCP_OPT_REQUESTED_IP = 50;
    public static final int DHCP_OPT_LEASE_TIME = 51;
    public static final int DHCP_OPT_MESSAGE_TYPE = 53;
    public static final int DHCP_OPT_SERVER_ID = 54;
    public static final int DHCP_OPT_END = 255;

    // DHCP message types
    public static final byte DHCP_DISCOVER = 1;
    public static final byte DHCP_OFFER = 2;
    public static final byte DHCP_REQUEST = 3;
    public static final byte DHCP_DECLINE = 4;
    public static final byte DHCP_ACK = 5;
    public static final byte DHCP_NAK = 6;
    public static final byte DHCP_RELEASE = 7;
    public static final byte DHCP_INFORM = 8;

    // Offset of vendor options field within BOOTP header (after file field at 108, length 128)
    private static final int VENDOR_OFFSET = 236;

    /**
     * Insert the DHCP magic cookie at the start of the vendor options field.
     * Required for DHCP servers to recognize this as a DHCP message (not plain BOOTP).
     */
    public void insertMagicCookie() {
        writeInt(VENDOR_OFFSET, DHCP_MAGIC_COOKIE);
        // Terminate vendor options field with END so insertOption() scan stops immediately.
        // The vendor options field (VENDOR_OFFSET+4 onwards) is otherwise uninitialized garbage,
        // which would cause insertOption() to scan past the buffer end.
        writeByte(VENDOR_OFFSET + 4, (byte) DHCP_OPT_END);
    }

    /**
     * Insert a DHCP option at the current position in the vendor options field.
     * Options are written sequentially starting after the magic cookie.
     * @param code  option code
     * @param value option value bytes (may be null for single-byte pad/end options)
     * @return offset of the next free byte after this option
     */
    public int insertOption(int code, byte[] value) {
        int pos = VENDOR_OFFSET + 4; // start after magic cookie
        // Find end of existing options (scan for END option or pad bytes)
        while (pos < buf.size() - 1) {
            int c = readByte(pos) & 0xFF;
            if (c == DHCP_OPT_END || c == DHCP_OPT_PAD) {
                pos++;
                if (c == DHCP_OPT_END) break;
                continue;
            }
            int len = readByte(pos + 1) & 0xFF;
            pos += 2 + len;
        }
        // Write option
        writeByte(pos, (byte) code);
        if (code == DHCP_OPT_END || code == DHCP_OPT_PAD) {
            // single byte, no length
            return pos + 1;
        }
        writeByte(pos + 1, (byte) (value != null ? value.length : 0));
        if (value != null) {
            writeBytes(pos + 2, value);
        }
        return pos + 2 + (value != null ? value.length : 0);
    }

    /**
     * Insert a DHCP message type option (code 53).
     */
    public void insertMessageType(byte msgType) {
        insertOption(DHCP_OPT_MESSAGE_TYPE, new byte[] { msgType });
    }

    /**
     * Get the DHCP message type from the vendor options field.
     * @return message type byte, or -1 if not found
     */
    public byte getMessageType() {
        int pos = VENDOR_OFFSET + 4;
        while (pos < buf.size() - 1) {
            int c = readByte(pos) & 0xFF;
            if (c == DHCP_OPT_END) return -1;
            if (c == DHCP_OPT_PAD) { pos++; continue; }
            int len = readByte(pos + 1) & 0xFF;
            if (c == DHCP_OPT_MESSAGE_TYPE) {
                return (byte) readByte(pos + 2);
            }
            pos += 2 + len;
        }
        return -1;
    }

    /**
     * Get a DHCP option value by code.
     * @param code option code
     * @return option value bytes, or null if not found
     */
    public byte[] getOption(int code) {
        int pos = VENDOR_OFFSET + 4;
        while (pos < buf.size() - 1) {
            int c = readByte(pos) & 0xFF;
            if (c == DHCP_OPT_END) return null;
            if (c == DHCP_OPT_PAD) { pos++; continue; }
            int len = readByte(pos + 1) & 0xFF;
            if (c == code) {
                byte[] val = new byte[len];
                readBytes(pos + 2, val);
                return val;
            }
            pos += 2 + len;
        }
        return null;
    }
}
