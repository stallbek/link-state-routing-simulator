package socs.network.message;

import java.io.*;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;

// Message format for everything
public class SOSPFPacket implements Serializable {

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
  public boolean accepted; // used by attach reply

  //common header (describe the sender)
  public short sospfType; 
  //0 - HELLO, 1 - LinkState Update(LSAUPDATE), 2 - Application Message
  //3 - ATTACH_REQUEST, 4 - ATTACH_REPLY
  public String routerID;

  //used by HELLO message to identify the sender of the message
  //e.g. when router A sends HELLO to its neighbor, it has to fill this field with its own
  //simulated IP address
  public String neighborID; //neighbor's simulated IP address

  //used by LSAUPDATE
  public Vector<LSA> lsaArray = null; // null unless the packet is an LSAUPDATE

  //used by Application Message
  public String message; //user inputted message payload

}
