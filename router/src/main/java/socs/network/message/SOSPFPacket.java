package socs.network.message;

import java.io.*;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;

// Message format for everything
public class SOSPFPacket implements Serializable {

  public static final short HELLO = 0;
  public static final short LSAUPDATE = 1;
  public static final short APPLICATION_MESSAGE = 2;
  public static final short ATTACH_REQUEST = 3;
  public static final short ATTACH_REPLY = 4;
  public static final short WEIGHT_UPDATE = 5;
  public static final short LINK_DOWN = 6;
  public static final short ROUTER_DOWN = 7;
  public static final short HEARTBEAT = 8;
  public static final short HEARTBEAT_ACK = 9;

  // set by connect so receiver skips the Y/N prompt
  public boolean autoAccept;

  //for inter-process communication
  // Sender's real socket address
  // receiver needs these to fill in the process of the new RouterDescription when it creates a Link for an incoming attach
  public String srcProcessIP;
  public short srcProcessPort;

  //simulated IP address
  public String srcIP;
  public String dstIP;

  // weight and accept/reject result
  public short weight; // used by attach request
  public boolean accepted; // attach reply or heartbeat adjacency confirmation

  //common header (describe the sender) see final constants above
  public short sospfType; 

  public String routerID;
  //used by HELLO message to identify the sender of the message
  //e.g. when router A sends HELLO to its neighbor, it has to fill this field with its own
  //simulated IP address
  public String neighborID; //neighbor's simulated IP address


  public Vector<LSA> lsaArray = null; // null unless the packet is an LSAUPDATE

  //used by Application Message
  public String message; //user inputted message payload

}
