package socs.network.node;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import socs.network.message.SOSPFPacket;
import socs.network.util.Configuration;


public class Router {

  protected LinkStateDatabase lsd;

  RouterDescription rd = new RouterDescription();

  //assuming that all routers are with 4 ports
  Link[] ports = new Link[4];

  private ServerSocket ss;

  // user's ans queue
  private BlockingQueue<String> attachAnswers = new LinkedBlockingQueue<>();

  // shared between threads
  // True while an attach prompt is waiting for Y/N
  volatile private boolean awaitingAttachAnswer = false;

  // prompt lock: must never be replaced
  final private Object promptLock = new Object();


  public Router(Configuration config) {
    rd.simulatedIPAddress = config.getString("socs.network.router.ip");
    rd.processIPAddress = config.getString("socs.network.router.processIP");
    rd.processPortNumber = config.getShort("socs.network.router.processPort");
    lsd = new LinkStateDatabase(rd);
    try {
      ss = new ServerSocket(rd.processPortNumber);
    } catch (IOException e) {
      System.out.println("Could not bind to port " + rd.processPortNumber + "; is another router already using it?");
      System.exit(1); // A router that can't listen shouldn't keep running
    }
  }


  private void printBanner() {

    System.out.println("========================================");
    System.out.println("Process IP        : " + rd.processIPAddress);
    System.out.println("Process Port      : " + rd.processPortNumber);
    System.out.println("Simulated IP      : " + rd.simulatedIPAddress);
    System.out.println("========================================");
    
  }

  public void launchRouter() {
    printBanner();
    // background accept loop goes here
    // 1. a background thread
    Thread listenerThread = new Thread(() -> {
      // 2. loop forever: (needs a try/catch inside the loop: if connection fails, print err and keep accepting others)
      // call accept() on server socket, blocks until someone connects, returns a Socket for that connection
      // go back to accept()
      while (true) {
        try {
          Socket clientSocket = ss.accept();
          // handler thread for this socket (requestHandler)
          // print socket info like "connection received from..."
          Thread socketThread = new Thread(() -> {
            requestHandler(clientSocket);
          });
          socketThread.start();
        
        } catch (IOException e) {
          System.out.println("Error caught inside listener loop!");
          System.out.println(e.getMessage());
        }
      }
    });
    // marks it as a background helper
    listenerThread.setDaemon(true);
    listenerThread.start(); // returns immediately
  
  }

  /**
   * output the shortest path to the given destination ip
   * <p/>
   * format: source ip address  -> ip address -> ... -> destination ip
   *
   * @param destinationIP the ip adderss of the destination simulated router
   */
  private void processDetect(String destinationIP) {

  }

  /**
   * disconnect with the router identified by the given destination ip address
   * Notice: this command should trigger the synchronization of database
   *
   * @param portNumber the port number which the link attaches at
   */
  private void processDisconnect(short portNumber) {

  }

  // Check if a router is trying to attach itself
  private boolean isSelf(String targetSimulatedIP){
    return (rd.simulatedIPAddress.equals(targetSimulatedIP));
  }

  // Check if the source router still have null port, if no, return -1
  // Else, return the index of the first null port, and store the link
  private synchronized int findFreePort(Link link){
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] == null) {
        ports[i] = link;
        return i;
      }
    }
    return -1;
  }

  private synchronized int findFreePort(){
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] == null) {
        return i;
      }
    }
    return -1;
  }

  // Check if the sender's non-null port already has the target
  private synchronized boolean isAlreadyAttached(String targetSimulatedIP){
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] != null) {
        if (ports[i].router2.simulatedIPAddress.equals(targetSimulatedIP)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * attach the link to the remote router, which is identified by the given simulated ip;
   * to establish the connection via socket, you need to indentify the process IP and process Port;
   * additionally, weight is the cost to transmitting data through the link
   * <p/>
   * NOTE: this command should not trigger link database synchronization
   */
  private void processAttach(String processIP, short processPort,
                             String simulatedIP, short weight) {

    // TODO: PA1 client side
    if (isSelf(simulatedIP)) {
      System.out.println("Cannot attach to yourself ( " + simulatedIP + " )");
      return;
    }
    if (findFreePort() == -1) {
      System.out.println("This Router has no free ports!");
      return;
    }
    if (isAlreadyAttached(simulatedIP)) {
      System.out.println("Already attached to " + simulatedIP);
      return;
    }

    // Open the Socket
    try (Socket s = new Socket(processIP, processPort);) {
      // Get the socket's raw output stream
      ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
      oos.flush(); // header is already on its way
      // Get the raw input stream
      ObjectInputStream ois = new ObjectInputStream(s.getInputStream());

      SOSPFPacket request = new SOSPFPacket();
      request.sospfType = 3; // ATTACH_REQUEST
      request.srcProcessPort = rd.processPortNumber;
      request.srcProcessIP = rd.processIPAddress;
      request.srcIP = rd.simulatedIPAddress;
      request.routerID = rd.simulatedIPAddress;
      request.neighborID = rd.simulatedIPAddress; // Note: come back to this when dealing with neighbour?
      request.dstIP = simulatedIP;
      request.weight = weight;

      // Send it
      oos.writeObject(request);
      oos.flush();

      // Read reply
      // Blocks till target router sends something back(user's Y or N)
      SOSPFPacket reply = (SOSPFPacket) ois.readObject();
      // Check if sospfType is ATTACH_REPLY
      if (reply.sospfType != 4) {
        // print err and stop
        System.out.println("Unexpected reply (" + reply.sospfType + ") from " + simulatedIP +"; attach aborted");
        return;
      }
      
      if (reply.accepted) {
        // create rd for the target
        RouterDescription targetRd = new RouterDescription();
        targetRd.processIPAddress = processIP;
        targetRd.simulatedIPAddress = simulatedIP;
        targetRd.processPortNumber = processPort;
        // targetRd.status = null; No HELLO exchanged yet

        // create Link with rd as router1
        Link link = new Link(rd, targetRd);
        link.weight = weight;
        // store the link in a free port
        // Note: targetRD has already stored its side of the link at this point, so the two routers disagree
        int portNum = findFreePort(link);
        if (portNum == -1) {
          System.out.println("Attach accepted by "+ simulatedIP +", but no free port is left.");
          return;
        }
        // confirm
        System.out.println("Attached to "+ simulatedIP +" on port "+ portNum +".");
      } else {
        // rejected
        System.out.println("Your attach request has been rejected;");
      }


    } catch (IOException | ClassNotFoundException e) {
      // ConnectException: nothing is listening at that address and port
      // OR UnknownHostException: the process IP isn't a valid address
      System.out.println("Attach to " + processIP + ":" + processPort + " failed.");
      System.out.println(e.getMessage());

    }
               
  }


  /**
   * process request from the remote router. 
   * For example: when router2 tries to attach router1. Router1 can decide whether it will accept this request. 
   * The intuition is that if router2 is an unknown/anomaly router, it is always safe to reject the attached request from router2.
   */
  private void requestHandler(Socket s) {
    // TODO: PA1 server side
    try (Socket sTemp = s) {
      ObjectOutputStream oos = new ObjectOutputStream(sTemp.getOutputStream());
      oos.flush();
      ObjectInputStream ois = new ObjectInputStream(sTemp.getInputStream());
      
      SOSPFPacket request = (SOSPFPacket) ois.readObject();
      // check type
      if (request.sospfType != 3) { // not ATTACH_REQUEST
        // TODO: start needs to add HELLO here later
        System.out.println("Unknown packet type " + request.sospfType + " from " + request.srcIP);
        return;
      }
      // handle the attach

      boolean accepted = false;

      // auto reject
      if (isAlreadyAttached(request.srcIP)) {
        // rejects without asking the user
        System.out.println("Rejected attach from " + request.srcIP + ": already attached.");
      } else if (findFreePort() == -1) {
        // rejects without asking the user
        System.out.println("Rejected attach from " + request.srcIP + ": no free port.");

      } else {
        String ans = "";
        // prompt lock
        synchronized(promptLock){
          // set the flag to true
          awaitingAttachAnswer = true;
          
          // print the prompt 
          System.out.println("received HELLO from " + request.srcIP + ";");
          System.out.println("Do you accept this request? (Y/N)");

          // take an ans from the queue. The handler waits here
          try {
            ans = attachAnswers.take();
            
          } catch (InterruptedException e) {
            ans = "N"; // if waiting is interrupted, this is safe
          } finally {
            // set the flag back to false
            awaitingAttachAnswer = false;
          }
        }
        // act on the ans
        if (ans.trim().equalsIgnoreCase("Y")) {

          RouterDescription srcRd = new RouterDescription();
          srcRd.processIPAddress = request.srcProcessIP;
          srcRd.simulatedIPAddress = request.srcIP;
          srcRd.processPortNumber = request.srcProcessPort;
          // srcRd.status = null; No HELLO exchanged yet

          Link link = new Link(rd, srcRd);
          link.weight = request.weight;
          int portNum = findFreePort(link);
          if (portNum == -1) {
            accepted = false;
            System.out.println("Rejected attach from " + request.srcIP + ": no free port.");
          } else {
            accepted = true;
            System.out.println("Accepted attach from " + request.srcIP + " on port " + portNum);
          }
        } else { // anything else counts as rejection
          System.out.println("You rejected the attach request;");
        }
      }
      // build and send reply
      SOSPFPacket replyPacket = new SOSPFPacket();
      replyPacket.sospfType = 4; // ATTACH_REPLY
      replyPacket.accepted = accepted;
      // can also fill the other fields but processAttach does not really use them

      oos.writeObject(replyPacket);
      oos.flush();

    } catch (IOException | ClassNotFoundException e) {
      // handle exception
      System.out.println("Error caught while handling socket!");
      System.out.println(e.getMessage());
    }
  }

  /**
   * Called by requestHandler for type 0, using its already-open streams.
   * Router A is the client that starts the exchange; router B is this server.
   * Reply to the first HELLO, then wait for the final HELLO on the same socket.
   * The caller handles exceptions and closes the connection.
   */
  //Overall server side handler for Start command
  //Stalbek
  private void requestStartServer(SOSPFPacket helloFromRouterA, ObjectOutputStream out, ObjectInputStream in)
          throws IOException, ClassNotFoundException {

    RouterDescription routerB = this.rd; //Server
    Link linkToRouterA = null;

    // Multiple connection threads share this router, so check ports and change
    // the neighbor's state one thread at a time. Do socket I/O outside this block.
    synchronized (this) {
      for (Link link : this.ports) {
        if (link != null && link.router2.simulatedIPAddress.equals(helloFromRouterA.srcIP)) {
          linkToRouterA = link;
          break;
        }
      }

      if (linkToRouterA == null) {
        System.out.println("No attached neighbor " + helloFromRouterA.srcIP);
        return;
      }

      //Set A status to INIT part
      System.out.println("received HELLO from " + helloFromRouterA.srcIP + ";");
      if (linkToRouterA.router2.status == null) {
        linkToRouterA.router2.status = RouterStatus.INIT;
        System.out.println("set " + helloFromRouterA.srcIP + " STATE to INIT;");
      }
    }

    // HELLO_ACK from router B to router A
    SOSPFPacket helloFromRouterB = new SOSPFPacket();
    helloFromRouterB.sospfType = 0;
    helloFromRouterB.srcProcessIP = routerB.processIPAddress;
    helloFromRouterB.srcProcessPort = routerB.processPortNumber;
    helloFromRouterB.srcIP = routerB.simulatedIPAddress;
    helloFromRouterB.dstIP = helloFromRouterA.srcIP;
    helloFromRouterB.routerID = routerB.simulatedIPAddress;
    helloFromRouterB.neighborID = routerB.simulatedIPAddress;
    out.writeObject(helloFromRouterB);
    out.flush();

    // HELLO_ACK from router A to Router B, the third and final one, so it will set A status to two_way
    SOSPFPacket finalHelloFromRouterA = (SOSPFPacket) in.readObject();
    if (finalHelloFromRouterA.sospfType == 0
        && helloFromRouterA.srcIP.equals(finalHelloFromRouterA.srcIP)) {
      // Protect the shared neighbor state from simultaneous connection threads
      synchronized (this) {
        System.out.println("received HELLO from " + finalHelloFromRouterA.srcIP + ";");
        if (linkToRouterA.router2.status != RouterStatus.TWO_WAY) {
          linkToRouterA.router2.status = RouterStatus.TWO_WAY;
          System.out.println("set " + finalHelloFromRouterA.srcIP + " STATE to TWO_WAY;");
        }
      }
    }
  }

  // Client side of START: router A sends HELLO to the attached router B
  //Stalbek
  private void requestStartClient(Link link) {
    RouterDescription routerA = this.rd; // Client
    RouterDescription routerB = link.router2; // Server

    //Socket opening like in attach()
    try (Socket s = new Socket(routerB.processIPAddress, routerB.processPortNumber)) {
      ObjectOutputStream out = new ObjectOutputStream(s.getOutputStream());
      out.flush();
      ObjectInputStream in = new ObjectInputStream(s.getInputStream());

      // First HELLO from router A to router B
      SOSPFPacket helloFromRouterA = new SOSPFPacket();
      helloFromRouterA.sospfType = 0;
      helloFromRouterA.srcProcessIP = routerA.processIPAddress;
      helloFromRouterA.srcProcessPort = routerA.processPortNumber;
      helloFromRouterA.srcIP = routerA.simulatedIPAddress;
      helloFromRouterA.dstIP = routerB.simulatedIPAddress;
      helloFromRouterA.routerID = routerA.simulatedIPAddress;
      helloFromRouterA.neighborID = routerA.simulatedIPAddress;
      out.writeObject(helloFromRouterA);
      out.flush();

      // Wait for router B's HELLO reply.
      SOSPFPacket helloFromRouterB = (SOSPFPacket) in.readObject();
      if (helloFromRouterB.sospfType != 0
          || !routerB.simulatedIPAddress.equals(helloFromRouterB.srcIP)) {
        System.out.println("Different router HELLO reply: " + routerB.simulatedIPAddress);
        return;
      }
      // Protect the shared neighbor state from simultaneous connection threads
      synchronized (this) {
        System.out.println("received HELLO from " + routerB.simulatedIPAddress + ";");
        if (routerB.status != RouterStatus.TWO_WAY) {
          routerB.status = RouterStatus.TWO_WAY;
          System.out.println("set " + routerB.simulatedIPAddress + " STATE to TWO_WAY;");
        }
      }

      // Third and final HELLO_ACK from A to B (server) so B could set status of A to TWO_WAY
      out.writeObject(helloFromRouterA);
      out.flush();
    } catch (IOException | ClassNotFoundException e) {
      System.out.println("Start with " + routerB.simulatedIPAddress + " failed.");
      System.out.println(e.getMessage());
    }
  }

  /**
   * Called by requestHandler for type 0, using its already-open streams.
   * Router A is the client that starts the exchange; router B is this server.
   * Reply to the first HELLO, then wait for the final HELLO on the same socket.
   * The caller handles exceptions and closes the connection.
   */
  //Overall server side handler for Start command
  private void requestStartServer(SOSPFPacket helloFromRouterA, ObjectOutputStream out, ObjectInputStream in)
          throws IOException, ClassNotFoundException {

    RouterDescription routerB = this.rd; //Server
    Link linkToRouterA = null;

    // Multiple connection threads share this router, so check ports and change
    // the neighbor's state one thread at a time. Do socket I/O outside this block.
    synchronized (this) {
      for (Link link : this.ports) {
        if (link != null && link.router2.simulatedIPAddress.equals(helloFromRouterA.srcIP)) {
          linkToRouterA = link;
          break;
        }
      }

      if (linkToRouterA == null) {
        System.out.println("No attached neighbor " + helloFromRouterA.srcIP);
        return;
      }

      //Set A status to INIT part
      System.out.println("received HELLO from " + helloFromRouterA.srcIP + ";");
      if (linkToRouterA.router2.status == null) {
        linkToRouterA.router2.status = RouterStatus.INIT;
        System.out.println("set " + helloFromRouterA.srcIP + " STATE to INIT;");
      }
    }

    // HELLO_ACK from router B to router A
    SOSPFPacket helloFromRouterB = new SOSPFPacket();
    helloFromRouterB.sospfType = 0;
    helloFromRouterB.srcProcessIP = routerB.processIPAddress;
    helloFromRouterB.srcProcessPort = routerB.processPortNumber;
    helloFromRouterB.srcIP = routerB.simulatedIPAddress;
    helloFromRouterB.dstIP = helloFromRouterA.srcIP;
    helloFromRouterB.routerID = routerB.simulatedIPAddress;
    helloFromRouterB.neighborID = routerB.simulatedIPAddress;
    out.writeObject(helloFromRouterB);
    out.flush();

    // HELLO_ACK from router A to Router B, the third and final one, so it will set A status to two_way
    SOSPFPacket finalHelloFromRouterA = (SOSPFPacket) in.readObject();
    if (finalHelloFromRouterA.sospfType == 0
        && helloFromRouterA.srcIP.equals(finalHelloFromRouterA.srcIP)) {
      // Protect the shared neighbor state from simultaneous connection threads
      synchronized (this) {
        System.out.println("received HELLO from " + finalHelloFromRouterA.srcIP + ";");
        if (linkToRouterA.router2.status != RouterStatus.TWO_WAY) {
          linkToRouterA.router2.status = RouterStatus.TWO_WAY;
          System.out.println("set " + finalHelloFromRouterA.srcIP + " STATE to TWO_WAY;");
        }
      }
    }
  }

  /**
   * broadcast Hello to neighbors and handles the INIT/TWO_wAY transitions
   */
  //Stalbek
  private void processStart() {
    for (int i = 0; i < this.ports.length; i++) {
      Link link;
      // This router can be used by multiple threads, so only one thread at a
      // time should check this port and the neighbor's state, to prevent the race condiiton
      synchronized (this) {
        link = this.ports[i];
        if (link == null || link.router2.status == RouterStatus.TWO_WAY) {
          continue;
        }
      }
      requestStartClient(link);
    }
  }

  /**
   * attach the link to the remote router, which is identified by the given simulated ip;
   * to establish the connection via socket, you need to indentify the process IP and process Port;
   * additionally, weight is the cost to transmitting data through the link
   * <p/>
   * This command does trigger the link database synchronization
   */
  private void processConnect(String processIP, short processPort,
                              String simulatedIP, short weight) {

  }

  /**
   * output the neighbors of the routers
   */
  //Stalbek
  private void processNeighbors() {
    synchronized (this) {
      for (Link link : this.ports) {

        if (link != null && link.router2.status == RouterStatus.TWO_WAY) {
          System.out.println(link.router2.simulatedIPAddress);
        }
      }
    }
  }

  /**
   * disconnect with all neighbors and quit the program
   */
  private void processQuit() {
    // maybe have to call System.exit itself since it's not in the terminal

  }

  /**
   * update the weight of an attached link
   */
  private void updateWeight(String processIP, short processPort,
                             String simulatedIP, short weight){

  }

  /**
   * update the weight of a specific port.
   * This change should trigger synchronization of the Link State Database by sending 
   * a Link State Advertisement (LSA) update to all neighboring routers in the topology.
   *
   * @param portNumber the port number (0-3) to update
   * @param newWeight the new weight/cost for the link attached to this port
   */
  private void processUpdate(short portNumber, short newWeight) {

  }

  /**
   * send an application-level message from this router to the destination router.
   * The message must be forwarded hop-by-hop according to the current shortest path.
   * <p/>
   * When you run send, the window of the router where you run the command should print:
   * "Sending message to <Destination IP>"
   * <p/>
   * For each intermediate router on the shortest path (excluding the source and destination), 
   * the router window should print:
   * "Forwarding packet from <Source IP> to <Destination IP>"
   * <p/>
   * When the destination router receives the message, the router window should print:
   * "Received message from <Source IP>:"
   * "<Message>"
   *
   * @param destinationIP the simulated IP address of the destination router
   * @param message the message content to send
   */
  private void processSend(String destinationIP, String message) {

  }
  /**
   * handle incoming application message packet.
   * This method should be called when a router receives a SOSPFPacket with sospfType = 2 (Application Message).
   * <p/>
   * If this router is the destination (packet.dstIP equals this router's simulatedIPAddress):
   * - Print "Received message from <Source IP>:"
   * - Print the message content
   * <p/>
   * If this router is an intermediate router:
   * - Print "Forwarding packet from <Source IP> to <Destination IP>"
   * - Forward the packet to the next hop on the shortest path to the destination
   * - Do NOT print or inspect the message payload
   *
   * @param packet the received application message packet
   */
  private void handleApplicationMessage(socs.network.message.SOSPFPacket packet) {

  }

  public void terminal() {
    try {
      InputStreamReader isReader = new InputStreamReader(System.in);
      BufferedReader br = new BufferedReader(isReader);
      while (true) {
        System.out.print(">> ");
        String command = br.readLine();
        if (command == null) {
          break;
        }
        // if the flag is true, put the line in queue and skip command handling
        if (awaitingAttachAnswer) {
          attachAnswers.offer(command);
          
        } else { // otw handle it as a command
          try {
            if (command.startsWith("detect ")) {
              String[] cmdLine = command.split(" ");
              processDetect(cmdLine[1]);
            } else if (command.startsWith("disconnect ")) {
              String[] cmdLine = command.split(" ");
              processDisconnect(Short.parseShort(cmdLine[1]));
            } else if (command.startsWith("quit")) {
              processQuit();
              break; // Note: Temporary. Since quit should be the only command that exits the console.
            } else if (command.startsWith("attach ")) {
              String[] cmdLine = command.split(" ");
              // deal with missing arguments here
              if (cmdLine.length >= 5) {
                processAttach(cmdLine[1], Short.parseShort(cmdLine[2]),
                      cmdLine[3], Short.parseShort(cmdLine[4]));
              } else {
                System.out.println("attach [Process IP] [Process Port] [IP Address] [Link Weight]");
              }
            } else if (command.equals("start")) {
              processStart();
            } else if (command.startsWith("connect ")) { 
              String[] cmdLine = command.split(" ");
              processConnect(cmdLine[1], Short.parseShort(cmdLine[2]),
                      cmdLine[3], Short.parseShort(cmdLine[4]));
            } else if (command.equals("neighbors")) {
              //output neighbors
              processNeighbors();
            } else if (command.startsWith("send ")) {
              //send [Destination IP] [Message]
              String[] cmdLine = command.split(" ", 3);
              if (cmdLine.length >= 3) {
                processSend(cmdLine[1], cmdLine[2]);
              } else {
                System.out.println("Usage: send [Destination IP] [Message]");
              }
            } else if (command.startsWith("update ")) {
              //update [port_number] [new_weight]
              String[] cmdLine = command.split(" ");
              if (cmdLine.length >= 3) {
                processUpdate(Short.parseShort(cmdLine[1]), Short.parseShort(cmdLine[2]));
              } else {
                System.out.println("Usage: update [port_number] [new_weight]");
              }
            } else {
              //invalid command
              System.out.println("Unknown command: " + command);
            }
            
          } catch (Exception e) {
            System.out.println("Invalid command: " + e.getMessage());
          }
        }
        // System.out.print(">> ");
        // command = br.readLine();
      }
      isReader.close();
      br.close();
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

}
