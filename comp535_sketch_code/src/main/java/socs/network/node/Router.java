package socs.network.node;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import socs.network.message.SOSPFPacket;
import socs.network.message.LSA;
import socs.network.util.Configuration;
import static socs.network.message.SOSPFPacket.*;


public class Router {

  protected LinkStateDatabase lsd;

  RouterDescription rd = new RouterDescription();

  //assuming that all routers are with 4 ports
  Link[] ports = new Link[4];
  // true: port claimed by an attach that's still waiting for a reply
  private boolean[] reservedPorts = {false, false, false, false};

  private ServerSocket ss;

  // user's ans queue
  private BlockingQueue<String> attachAnswers = new LinkedBlockingQueue<>();

  // shared between threads
  // True while an attach prompt is waiting for Y/N
  volatile private boolean awaitingAttachAnswer = false;

  // prompt lock: must never be replaced
  final private Object promptLock = new Object();

  // [0] hello, [1] lsaupdate and etc...
  private final long[] sentMessages = new long[HEARTBEAT_ACK + 1];
  private final long[] receivedMessages = new long[HEARTBEAT_ACK + 1];
  private final Object statsLock = new Object();

  // used in connect to check if start has been run or not
  private volatile boolean started = false;
  // Protected by this router's monitor.
  private boolean shuttingDown = false;
  private HeartbeatMonitor heartbeatMonitor;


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
    synchronized (this) {
      if (shuttingDown || heartbeatMonitor != null) return;
      heartbeatMonitor = new HeartbeatMonitor(this::probeNeighbor, this::handleHeartbeatFailure);
      for (Link link : ports) {
        if (link != null) heartbeatMonitor.watch(link);
      }
    }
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
          if (ss.isClosed()) {
            break;
          }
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
   * format: source ip address  -> (weight) ip address -> () ... -> (weight) destination ip
   *
   * @param destinationIP the ip adderss of the destination simulated router
   */
  private void processDetect(String destinationIP) {
    // PA2
    // hold the LSDB lock for the whole thing so the LSDB can't change between computing the path and looking up its weights
    synchronized(lsd) {
      List<String> shortestPath = lsd.getShortestPath(destinationIP);
      if (shortestPath.isEmpty()) {
        System.out.println("Path not found");
      } else {
        // format it
        StringBuilder sb = new StringBuilder();
        sb.append("Path found: ");
        sb.append(shortestPath.get(0));
        for (int i = 1; i < shortestPath.size(); i++) {
          int weight = lsd.lookUpWeight(shortestPath.get(i - 1), shortestPath.get(i));
          sb.append(" -> (");
          sb.append(weight);
          sb.append(") ");
          sb.append(shortestPath.get(i));
        }
        System.out.println(sb);
      }
    }
  }

  /**
   * disconnect with the router identified by the given destination ip address
   * Notice: this command should trigger the synchronization of database
   *
   * @param portNumber the port number which the link attaches at
   */
  //Stalbek
  private void processDisconnect(short portNumber) {
    Link link;
    synchronized (this) {
      if (portNumber < 0 || portNumber >= ports.length) {
        System.out.println("Invalid port: must be between 0 and 3");
        return;
      }
      link = ports[portNumber];
      if (link == null) {
        System.out.println("Port " + portNumber + " is unused");
        return;
      }
      removeLocalAdjacency(link);
    }

    // Local removal is committed before any potentially failing network I/O
    System.out.println("Port " + portNumber + " disconnected");
    notifyAdjacencyDown(link.router2, LINK_DOWN);
    System.out.println("Broadcasting LSAUPDATE");
    broadcastLSAUpdate(null);
  }

  //Stalbek
  // Clear only this link instance, a replacement attachment must not be removed
  private synchronized boolean removeLocalAdjacency(Link expectedLink) {
    if (expectedLink == null) {
      return false;
    }
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] == expectedLink) {
        if (heartbeatMonitor != null) heartbeatMonitor.unwatch(expectedLink);
        ports[i] = null;
        expectedLink.router2.status = null;
        lsd.removeLocalLink(expectedLink.router2.simulatedIPAddress);
        return true;
      }
    }
    return false;
  }

  //Stalbek
  private synchronized boolean isAttachedLink(Link expectedLink) {
    if (shuttingDown) return false;
    for (Link link : ports) {
      if (link == expectedLink) {
        return true;
      }
    }
    return false;
  }

  private boolean matchesEndpoint(RouterDescription neighbor, SOSPFPacket packet) {
    return neighbor.simulatedIPAddress.equals(packet.srcIP)
        && neighbor.processIPAddress.equals(packet.srcProcessIP)
        && neighbor.processPortNumber == packet.srcProcessPort;
  }

  private SOSPFPacket heartbeatPacket(String destinationIP, short type) {
    SOSPFPacket packet = new SOSPFPacket();
    packet.sospfType = type;
    packet.srcIP = rd.simulatedIPAddress;
    packet.dstIP = destinationIP;
    packet.srcProcessIP = rd.processIPAddress;
    packet.srcProcessPort = rd.processPortNumber;
    packet.routerID = rd.simulatedIPAddress;
    return packet;
  }

  private boolean probeNeighbor(Link link) {
    if (!isAttachedLink(link)) return false;
    RouterDescription neighbor = link.router2;
    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress(neighbor.processIPAddress, neighbor.processPortNumber), 1000);
      socket.setSoTimeout(1000);
      ObjectOutputStream out = new ObjectOutputStream(socket.getOutputStream());
      out.flush();
      ObjectInputStream in = new ObjectInputStream(socket.getInputStream());
      sendAndCount(out, heartbeatPacket(neighbor.simulatedIPAddress, HEARTBEAT));
      SOSPFPacket reply = receiveAndCount(in);
      return reply != null && reply.sospfType == HEARTBEAT_ACK && reply.accepted
          && rd.simulatedIPAddress.equals(reply.dstIP) && matchesEndpoint(neighbor, reply);
    } catch (IOException | ClassNotFoundException | ClassCastException e) {
      return false;
    }
  }

  private void handleHeartbeat(SOSPFPacket request, ObjectOutputStream out) throws IOException {
    if (!rd.simulatedIPAddress.equals(request.dstIP)) return;
    SOSPFPacket reply = heartbeatPacket(request.srcIP, HEARTBEAT_ACK);
    synchronized (this) {
      if (!shuttingDown) {
        for (Link link : ports) {
          if (link != null && matchesEndpoint(link.router2, request)) {
            reply.accepted = true;
            break;
          }
        }
      }
    }
    sendAndCount(out, reply);
  }

  private void handleHeartbeatFailure(Link link) {
    synchronized (this) {
      if (shuttingDown || !removeLocalAdjacency(link)) return;
    }
    System.out.println("Adjacency to " + link.router2.simulatedIPAddress + " removed (heartbeat timeout)");
    broadcastLSAUpdate(null);
  }

  //Stalbek
  // One-way graceful failure notification, callers own local cleanup and flooding
  private void notifyAdjacencyDown(RouterDescription neighbor, short packetType) {
    if (packetType != LINK_DOWN && packetType != ROUTER_DOWN) {
      throw new IllegalArgumentException("Expected LINK_DOWN or ROUTER_DOWN");
    }
    SOSPFPacket packet = new SOSPFPacket();
    packet.sospfType = packetType;
    packet.srcIP = rd.simulatedIPAddress;
    packet.dstIP = neighbor.simulatedIPAddress;
    packet.srcProcessIP = rd.processIPAddress;
    packet.srcProcessPort = rd.processPortNumber;
    packet.routerID = rd.simulatedIPAddress;

    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress(neighbor.processIPAddress,
          neighbor.processPortNumber), 3000);
      socket.setSoTimeout(3000);
      ObjectOutputStream out = new ObjectOutputStream(socket.getOutputStream());
      out.flush();

      // Match the receivers object stream handshake, even though no reply follows
      ObjectInputStream in = new ObjectInputStream(socket.getInputStream());
      sendAndCount(out, packet);
    } catch (IOException e) {
      System.out.println("Adjacency notification to " + neighbor.simulatedIPAddress
          + " failed: " + e.getMessage());
    }
  }

  //Stalbek
  private void handleAdjacencyDown(SOSPFPacket packet) {
    if (!rd.simulatedIPAddress.equals(packet.dstIP)) {
      return;
    }
    boolean removed = false;
    synchronized (this) {
      for (Link link : ports) {
        if (link != null
            && link.router2.simulatedIPAddress.equals(packet.srcIP)
            && link.router2.processIPAddress.equals(packet.srcProcessIP)
            && link.router2.processPortNumber == packet.srcProcessPort) {
          removed = removeLocalAdjacency(link);
          break;
        }
      }
    }
    if (removed) {
      System.out.println("Adjacency to " + packet.srcIP + " removed");
      broadcastLSAUpdate(null);
    }
  }

  // Check if a router is trying to attach itself
  private boolean isSelf(String targetSimulatedIP){
    return (rd.simulatedIPAddress.equals(targetSimulatedIP));
  }

  // finds a free, unreserved port, claims it atomically, and returns its index or −1
  private synchronized int reservePort() {
    if (shuttingDown) return -1;
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] == null && !reservedPorts[i]) {
        reservedPorts[i] = true;
        return i;
      }
    }
    return -1;
  }
  
  

  // returns the index of the first null and unreserved port, and store the link
  private synchronized int findFreePort(Link link){
    if (shuttingDown) return -1;
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] == null && !reservedPorts[i]) {
        ports[i] = link;
        if (heartbeatMonitor != null) heartbeatMonitor.watch(link);
        return i;
      }
    }
    return -1;
  }

  private synchronized int findFreePort(){
    if (shuttingDown) return -1;
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] == null && !reservedPorts[i]) {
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

  // takes the index and the Link, and puts the link into that exact slot
  private synchronized boolean fillReservedPort(int portIndex, Link link) {
    if (shuttingDown) return false;
    if (portIndex == -1) {
      System.out.println("Cannot fill the port at index -1.");
      return false;
    }
    ports[portIndex] = link;
    if (heartbeatMonitor != null) heartbeatMonitor.watch(link);
    return true;
  }

  // takes the index and clears its reservation flag
  private synchronized void releaseReservation(int portIndex) {
    if (portIndex == -1) {
      System.out.println("Cannot release the port at index -1.");
      return;
    }
    reservedPorts[portIndex] = false;
  } 
  
  /**
   * attach the link to the remote router, which is identified by the given simulated ip;
   * to establish the connection via socket, you need to indentify the process IP and process Port;
   * additionally, weight is the cost to transmitting data through the link
   * <p/>
   * NOTE: this command should not trigger link database synchronization
   */
  private Link processAttach(String processIP, short processPort,
                             String simulatedIP, short weight, boolean autoAccept) {

    // attach client side
    if (isSelf(simulatedIP)) {
      System.out.println("Cannot attach to yourself ( " + simulatedIP + " )");
      return null;
    }
    if (isAlreadyAttached(simulatedIP)) {
      System.out.println("Already attached to " + simulatedIP);
      return null;
    }
    int reservedPortIndex = reservePort();
    if (reservedPortIndex == -1) {
      System.out.println("This Router has no free ports!");
      return null;
    }

    // Open the Socket
    try (Socket s = new Socket(processIP, processPort);) {
      // Get the socket's raw output stream
      ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
      oos.flush(); // header is already on its way
      // Get the raw input stream
      ObjectInputStream ois = new ObjectInputStream(s.getInputStream());

      SOSPFPacket request = new SOSPFPacket();
      request.sospfType = ATTACH_REQUEST;
      request.autoAccept = autoAccept; 
      request.srcProcessPort = rd.processPortNumber;
      request.srcProcessIP = rd.processIPAddress;
      request.srcIP = rd.simulatedIPAddress;
      request.routerID = rd.simulatedIPAddress;
      request.neighborID = rd.simulatedIPAddress; // Note: come back to this when dealing with neighbour?
      request.dstIP = simulatedIP;
      request.weight = weight;

      // Send it
      sendAndCount(oos, request);

      // Read reply
      // Blocks till target router sends something back(user's Y or N)
      SOSPFPacket reply = receiveAndCount(ois);
      // Check if sospfType is ATTACH_REPLY
      if (reply.sospfType != ATTACH_REPLY) {
        // print err and stop
        System.out.println("Unexpected reply (" + reply.sospfType + ") from " + simulatedIP +"; attach aborted");
        return null;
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
        // store the link in the reserved port
        if (!fillReservedPort(reservedPortIndex, link)) {
          return null;
        }
        // confirm
        System.out.println("Attached to "+ simulatedIP +" on port "+ reservedPortIndex +".");
        return link;
      } else {
        // rejected
        System.out.println("Your attach request has been rejected;");
        return null;
      }


    } catch (IOException | ClassNotFoundException e) {
      // ConnectException: nothing is listening at that address and port
      // OR UnknownHostException: the process IP isn't a valid address
      System.out.println("Attach to " + processIP + ":" + processPort + " failed.");
      System.out.println(e.getMessage());
      return null;

    } finally {
      // can release port's reservation unconditionally
      releaseReservation(reservedPortIndex);
    }
               
  }


  /**
   * process request from the remote router. 
   * For example: when router2 tries to attach router1. Router1 can decide whether it will accept this request. 
   * The intuition is that if router2 is an unknown/anomaly router, it is always safe to reject the attached request from router2.
   */
  private void requestHandler(Socket s) {
    // server side
    try (Socket sTemp = s) {
      ObjectOutputStream oos = new ObjectOutputStream(sTemp.getOutputStream());
      oos.flush();
      ObjectInputStream ois = new ObjectInputStream(sTemp.getInputStream());
      // SOSPFPacket request = (SOSPFPacket) ois.readObject();
      SOSPFPacket request = receiveAndCount(ois);
      switch (request.sospfType) {
        case HELLO:
          requestStartServer(request, oos, ois);
          break;
        case LSAUPDATE:
          handleLSAUpdate(request);
          break;
        case APPLICATION_MESSAGE: // PA2 JH
          handleApplicationMessage(request);
          break;
        case ATTACH_REQUEST:
          requestAttachServer(request, oos);
          break;
        case WEIGHT_UPDATE:
          handleWeightUpdate(request);
          break;
        case LINK_DOWN:
        case ROUTER_DOWN:
          handleAdjacencyDown(request);
          break;
        case HEARTBEAT:
          handleHeartbeat(request, oos);
          break;
        default:
          System.out.println("Unknown packet type " + request.sospfType + " from " + request.srcIP);
          break;
      }

    } catch (IOException | ClassNotFoundException e) {
      System.out.println("Error caught while handling socket!");
      System.out.println(e.getMessage());
    }
  }


  /**
   * Called by requestHandler for an ATTACH_REQUEST, it uses the already-open stream, 
   * and the caller handles exceptions and closes the socket.
   */ 
  private void requestAttachServer(SOSPFPacket request, ObjectOutputStream oos) throws IOException {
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
      
      // if autoAccept
      if (request.autoAccept) {
        ans = "Y";
      } else {
        // prompt lock
        synchronized(promptLock){
          awaitingAttachAnswer = true;
          
          System.out.println("received HELLO from " + request.srcIP + ";");
          System.out.println("Do you accept this request? (Y/N)");

          // take an ans from the queue. The handler waits here
          try {
            System.out.print("$ ");
            ans = attachAnswers.take();
            
          } catch (InterruptedException e) {
            ans = "N"; // if waiting is interrupted, this is safe
          } finally {
            awaitingAttachAnswer = false;
          }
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
        int portNum = findFreePort(link); // now it skips reserved ports
        if (portNum == -1) {
          accepted = false;
          System.out.println("Rejected attach from " + request.srcIP + ": no free port.");
        } else {
          accepted = true;
          if (request.autoAccept) {
            System.out.println("Accepted connect from " + request.srcIP + " on port " + portNum);
          } else {
            System.out.println("Accepted attach from " + request.srcIP + " on port " + portNum);
          }
        }
      } else { // anything else counts as rejection
        System.out.println("You rejected the attach request;");
      }
    }
    // build and send reply
    SOSPFPacket replyPacket = new SOSPFPacket();
    replyPacket.sospfType = ATTACH_REPLY; 
    replyPacket.accepted = accepted;
    // can also fill the other fields but processAttach does not really use them

    sendAndCount(oos, replyPacket);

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
    helloFromRouterB.sospfType = HELLO;
    helloFromRouterB.srcProcessIP = routerB.processIPAddress;
    helloFromRouterB.srcProcessPort = routerB.processPortNumber;
    helloFromRouterB.srcIP = routerB.simulatedIPAddress;
    helloFromRouterB.dstIP = helloFromRouterA.srcIP;
    helloFromRouterB.routerID = routerB.simulatedIPAddress;
    helloFromRouterB.neighborID = routerB.simulatedIPAddress;
    sendAndCount(out, helloFromRouterB);

    // HELLO_ACK from router A to Router B, the third and final one, so it will set A status to two_way
    SOSPFPacket finalHelloFromRouterA = receiveAndCount(in);
    
    if (finalHelloFromRouterA.sospfType == HELLO
        && helloFromRouterA.srcIP.equals(finalHelloFromRouterA.srcIP)) {
      // Protect the shared neighbor state from simultaneous connection threads
      synchronized (this) {
        if (!isAttachedLink(linkToRouterA)) {
          return;
        }
        System.out.println("received HELLO from " + finalHelloFromRouterA.srcIP + ";");
        if (linkToRouterA.router2.status != RouterStatus.TWO_WAY) {
          linkToRouterA.router2.status = RouterStatus.TWO_WAY;
          System.out.println("set " + finalHelloFromRouterA.srcIP + " STATE to TWO_WAY;");
        }
        lsd.updateLocalLink(linkToRouterA);
      }
      broadcastLSAUpdate(null);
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
      helloFromRouterA.sospfType = HELLO;
      helloFromRouterA.srcProcessIP = routerA.processIPAddress;
      helloFromRouterA.srcProcessPort = routerA.processPortNumber;
      helloFromRouterA.srcIP = routerA.simulatedIPAddress;
      helloFromRouterA.dstIP = routerB.simulatedIPAddress;
      helloFromRouterA.routerID = routerA.simulatedIPAddress;
      helloFromRouterA.neighborID = routerA.simulatedIPAddress;
      sendAndCount(out, helloFromRouterA);

      // Wait for router B's HELLO reply.
      SOSPFPacket helloFromRouterB = receiveAndCount(in);
      
      if (helloFromRouterB.sospfType != HELLO
          || !routerB.simulatedIPAddress.equals(helloFromRouterB.srcIP)) {
        System.out.println("Different router HELLO reply: " + routerB.simulatedIPAddress);
        return;
      }

      // Complete HELLO before publishing this adjacency in our own LSA
      sendAndCount(out, helloFromRouterA);

      // Protect the shared neighbor state from simultaneous connection threads
      synchronized (this) {
        if (!isAttachedLink(link)) {
          return;
        }
        System.out.println("received HELLO from " + routerB.simulatedIPAddress + ";");
        if (routerB.status != RouterStatus.TWO_WAY) {
          routerB.status = RouterStatus.TWO_WAY;
          System.out.println("set " + routerB.simulatedIPAddress + " STATE to TWO_WAY;");
        }
        lsd.updateLocalLink(link);
      }
      broadcastLSAUpdate(null);

    } catch (IOException | ClassNotFoundException e) {
      System.out.println("Start with " + routerB.simulatedIPAddress + " failed.");
      System.out.println(e.getMessage());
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
    started = true;
  }


  //Install newer advertisements and propagate only when the database changed
  // Stalbek
  private void handleLSAUpdate(SOSPFPacket packet) {
    LinkStateDatabase.MergeResult result;
    synchronized (this) {
      if (shuttingDown) return;
      result = lsd.mergeLSAs(packet.lsaArray);
    }
    if (result != LinkStateDatabase.MergeResult.UNCHANGED) {
      // The sender also needs our corrected LSA after same-IP restart recovery.
      broadcastLSAUpdate(result == LinkStateDatabase.MergeResult.LOCAL_REISSUED ? null : packet.srcIP);
    }
  }


  //Send the entire LSDB to TWO_WAY neighbors, excluding the sender when forwarding
  // Stalbek
  private void broadcastLSAUpdate(String excludedNeighborIP) {
    List<RouterDescription> neighbors = findNeighbors();
    Vector<LSA> advertisements = lsd.getCopy();
    sendLSAUpdate(neighbors, advertisements, excludedNeighborIP);
  }

  // Explicit recipients also allow quit to advertise after clearing its ports
  private void sendLSAUpdate(List<RouterDescription> neighbors,
                             Vector<LSA> advertisements, String excludedNeighborIP) {
    for (RouterDescription neighbor : neighbors) {
      if (neighbor.simulatedIPAddress.equals(excludedNeighborIP)) {
        continue;
      }

      SOSPFPacket packet = new SOSPFPacket();
      packet.sospfType = LSAUPDATE;
      packet.srcProcessIP = rd.processIPAddress;
      packet.srcProcessPort = rd.processPortNumber;
      packet.srcIP = rd.simulatedIPAddress;
      packet.dstIP = neighbor.simulatedIPAddress;
      packet.routerID = rd.simulatedIPAddress;
      packet.lsaArray = advertisements;

      try (Socket s = new Socket()) {
        s.connect(new InetSocketAddress(neighbor.processIPAddress, neighbor.processPortNumber), 3000);
        s.setSoTimeout(3000);
        ObjectOutputStream out = new ObjectOutputStream(s.getOutputStream());
        out.flush();

        // Read the receiver's stream header, matching the existing socket protocol
        ObjectInputStream in = new ObjectInputStream(s.getInputStream());
        sendAndCount(out, packet);
      }
      catch (IOException e) {
        System.out.println("LSAUPDATE ERROR " + neighbor.simulatedIPAddress
            + " failed " + e.getMessage());
      }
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

    // if start is not ran
    if (!started) {
      System.out.println("Must run start first before connect.");
      return;
    }
    Link connectLink = processAttach(processIP, processPort, simulatedIP, weight, true);
    if (connectLink == null) {
      return;
    }
    requestStartClient(connectLink);
    if (connectLink.router2.status == RouterStatus.TWO_WAY) {
      System.out.println("Link established with " + simulatedIP);
      System.out.println("Broadcasting LSAUPDATE.");
    }
  }

  // Return the established neighbors
  // Stalbek
  private synchronized List<RouterDescription> findNeighbors() {
    List<RouterDescription> neighbors = new ArrayList<>();
    for (Link link : ports) {
      if (link != null && link.router2.status == RouterStatus.TWO_WAY) {
        neighbors.add(link.router2);
      }
    }
    return neighbors;
  }

  /**
   * output the neighbors of the routers
   */
  //Stalbek
  private void processNeighbors() {
    for (RouterDescription neighbor : findNeighbors()) {
      System.out.println(neighbor.simulatedIPAddress);
    }
  }

  /**
   * disconnect with all neighbors and quit the program
   */
  private void processQuit() {
    List<RouterDescription> neighbors = new ArrayList<>();
    Vector<LSA> advertisements;
    synchronized (this) {
      if (shuttingDown) return;
      shuttingDown = true;
      if (heartbeatMonitor != null) heartbeatMonitor.close();
      for (int i = 0; i < ports.length; i++) {
        if (ports[i] != null) {
          neighbors.add(ports[i].router2);
          ports[i].router2.status = null;
          ports[i] = null;
        }
        reservedPorts[i] = false;
      }
      lsd.removeAllLocalLinks();
      advertisements = lsd.getCopy();
    }

    try {
      System.out.println("Broadcasting final LSAUPDATE");
      sendLSAUpdate(neighbors, advertisements, null);
      for (RouterDescription neighbor : neighbors) {
        notifyAdjacencyDown(neighbor, ROUTER_DOWN);
      }
    } finally {
      try {
        ss.close();
      } catch (IOException e) {
        System.out.println("Could not close listener: " + e.getMessage());
      }
      System.out.println("Router shutting down.");
    }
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
    // check port number
    if (portNumber > 3 || portNumber < 0) {
      System.out.println("Invalid Port Number for updating the weight.");
      return;
    }
    // check newWeight (Dijkstra breaks with negative weights)
    if (newWeight <= 0) {
      System.out.println("Cannot update to a weight less or equal to zero.");
      return;
    }

    
    RouterDescription neighbor;
    boolean weightUpdated;
    
    synchronized(this) {
      Link link = ports[portNumber];
      // reject if null
      if (link == null) {
        System.out.println("Cannot update weight on an unused port.");
        return;
      }
      // check if TWO_WAY
      if (link.router2.status != RouterStatus.TWO_WAY) {
        System.out.println("Cannot update weight on an unestablished link.");
        return;
      }
      // update weight
      link.weight = newWeight;
      weightUpdated = lsd.updateLocalLinkWeight(link.router2.simulatedIPAddress, newWeight);
      neighbor = link.router2;
    }

    if (!weightUpdated) {
      System.out.println("Link weight is already " + newWeight);
      return;
    }

    // send a WEIGHT_UPDATE packet to the neighbor
    SOSPFPacket packet = new SOSPFPacket();
    packet.sospfType = WEIGHT_UPDATE;
    packet.srcProcessIP = rd.processIPAddress;
    packet.srcProcessPort = rd.processPortNumber;
    packet.srcIP = rd.simulatedIPAddress;
    packet.dstIP = neighbor.simulatedIPAddress;
    packet.routerID = rd.simulatedIPAddress;
    packet.weight = newWeight;

    try (Socket s = new Socket(neighbor.processIPAddress, neighbor.processPortNumber);) {
      // create output stream 
      ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
      oos.flush();
      // even with no reply, the sender reads the receiver's stream header so the socket closes cleanly
      ObjectInputStream ois = new ObjectInputStream(s.getInputStream());
      sendAndCount(oos, packet);
    } catch (IOException e) {
      System.out.println("Updating weight to: " + neighbor.simulatedIPAddress + " failed because of the following error: " + e.getMessage());
    }

    broadcastLSAUpdate(null);
    System.out.println("Link weight updated");
    System.out.println("Broadcasting LSAUPDATE");

  }


  // handle weight update at the server side
  private void handleWeightUpdate(SOSPFPacket packet) {
    boolean weightUpdated = false;

    synchronized(this) {
      // find the link
      Link found = null;
      for (Link link : this.ports) {
        if (link != null && link.router2.simulatedIPAddress.equals(packet.srcIP)) {
          found = link;
          break;
        }

      }

      if (found == null) {
        System.out.println("No link to " + packet.srcIP + " is found for weight update.");
        return;
      } else {
        // set new weight
        found.weight = packet.weight;
        weightUpdated = lsd.updateLocalLinkWeight(packet.srcIP, packet.weight);
      }
    }

    if (weightUpdated) {
      System.out.println("Link weight to " + packet.srcIP + " updated to " + packet.weight);
      broadcastLSAUpdate(null);
    }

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
   * "Forwarding message from <Source IP> to <Destination IP>"
   * "Next hop: <Next IP>"
   * <p/>
   * When the destination router receives the message, the router window should print:
   * "Received message from <Source IP>;"
   * "Message: <Message>"
   *
   * @param destinationIP the simulated IP address of the destination router
   * @param message the message content to send
   */
  private void processSend(String destinationIP, String message) {
    // reject self
    if (isSelf(destinationIP)) {
      System.out.println("Cannot send to yourself");
      return;
    }
    System.out.println("Sending message to " + destinationIP);
    // build the message packet
    SOSPFPacket msgPacket = new SOSPFPacket();
    msgPacket.sospfType = APPLICATION_MESSAGE;
    msgPacket.srcProcessIP = rd.processIPAddress;
    msgPacket.srcProcessPort = rd.processPortNumber;
    msgPacket.srcIP = rd.simulatedIPAddress;
    msgPacket.dstIP = destinationIP;
    msgPacket.message = message;

    forwardToNextHop(msgPacket);
  }


  /**
   * handle incoming application message packet.
   * This method should be called when a router receives a SOSPFPacket with sospfType = 2 (Application Message).
   * <p/>
   * If this router is the destination (packet.dstIP equals this router's simulatedIPAddress):
   * - Print "Received message from <Source IP>;"
   * - "Message: <message>"
   * <p/>
   * If this router is an intermediate router:
   * - Print "Forwarding message from <Source IP> to <Destination IP>"
   * - Forward the packet to the next hop on the shortest path to the destination
   * - Do NOT print or inspect the message payload
   *
   * @param packet the received application message packet
   */
  private void handleApplicationMessage(SOSPFPacket packet) {
    // if it's for this router
    if (isSelf(packet.dstIP)) {
      System.out.println("Received message from " + packet.srcIP + ";");
      System.out.println("Message: " + packet.message);
    } else { 
      System.out.println("Forwarding message from " + packet.srcIP + " to " + packet.dstIP);
      forwardToNextHop(packet);
    }
  }

  // find a TWO_WAY neighbor's Link by simulated IP in ports, to get the process IP and port.
  private synchronized Link findTwoWayNeighbor(String neighborIP) {
    // loop over ports, skipping null
    for (int i = 0; i < ports.length; i++) {
      if (ports[i] != null) {
        if (ports[i].router2.simulatedIPAddress.equals(neighborIP) && ports[i].router2.status == RouterStatus.TWO_WAY) {
          return ports[i];
        }
      }
    }
    // return null if no slot matches
    return null;

  }

  // compute the path, take the next hop, find its link, open a socket, send the packet.
  private void forwardToNextHop(SOSPFPacket packet) {
    // compute the path with packet's dstIP
    List<String> shortestPath = lsd.getShortestPath(packet.dstIP);
    // check if there is a next hop 
    if (shortestPath.isEmpty()) {
      System.out.println("Path not found");
      return;
    } else if (shortestPath.size() == 1) {
      // dest is this router (callers handle the self case, this only guards against misuse)
      System.out.println("Cannot send to yourself!!!!!");
      return;
    } 
    String nextHop = shortestPath.get(1);
    Link neighborLink = findTwoWayNeighbor(nextHop);
    if (neighborLink == null) {
      System.out.println("The next hop " + nextHop + " is not a TWO_WAY neighbor");
      return;
    }
    System.out.println("Next hop: " + nextHop);
    // open a socket to neighborLink's router2 processIP and port
    try (Socket s = new Socket(neighborLink.router2.processIPAddress, neighborLink.router2.processPortNumber);) {
      // create output stream 
      ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
      oos.flush();
      // even with no reply, the sender reads the receiver's stream header so the socket closes cleanly
      ObjectInputStream ois = new ObjectInputStream(s.getInputStream());
      sendAndCount(oos, packet);
    } catch (IOException e) {
      System.out.println("Forwarding to the next hop: " + nextHop + " failed because of the following error: " + e.getMessage());
    }
  }


  // easier for stats to not miss-count
  // Stalbek
  private void sendAndCount(ObjectOutputStream oos, SOSPFPacket packet) throws IOException{
    oos.writeObject(packet);
    oos.flush();
    synchronized (statsLock) {
      if (packet.sospfType >= 0 && packet.sospfType < sentMessages.length) {
        sentMessages[packet.sospfType]++;
      }
    }
  }


  // Stalbek
  private SOSPFPacket receiveAndCount(ObjectInputStream ois) throws IOException, ClassNotFoundException {
    SOSPFPacket receivedPacket = (SOSPFPacket) ois.readObject();
    synchronized (statsLock) {
      if (receivedPacket.sospfType >= 0 && receivedPacket.sospfType < receivedMessages.length) {
        receivedMessages[receivedPacket.sospfType]++;
      }
    }
    return receivedPacket;
  }


  // Stalbek
  private void processStats() {
    synchronized (statsLock) {
      System.out.println("HELLO sent: " + sentMessages[HELLO]);
      System.out.println("HELLO received: " + receivedMessages[HELLO]);
      System.out.println("LSAUPDATE sent: " + sentMessages[LSAUPDATE]);
      System.out.println("LSAUPDATE received: " + receivedMessages[LSAUPDATE]);
      System.out.println("APP_MESSAGE sent: " + sentMessages[APPLICATION_MESSAGE]);
      System.out.println("APP_MESSAGE received: " + receivedMessages[APPLICATION_MESSAGE]);
      System.out.println("ATTACH_REQUEST sent: " + sentMessages[ATTACH_REQUEST]);
      System.out.println("ATTACH_REQUEST received: " + receivedMessages[ATTACH_REQUEST]);
      System.out.println("ATTACH_REPLY sent: " + sentMessages[ATTACH_REPLY]);
      System.out.println("ATTACH_REPLY received: " + receivedMessages[ATTACH_REPLY]);
      System.out.println("WEIGHT_UPDATE sent: " + sentMessages[WEIGHT_UPDATE]);
      System.out.println("WEIGHT_UPDATE received: " + receivedMessages[WEIGHT_UPDATE]);
      System.out.println("LINK_DOWN sent: " + sentMessages[LINK_DOWN]);
      System.out.println("LINK_DOWN received: " + receivedMessages[LINK_DOWN]);
      System.out.println("ROUTER_DOWN sent: " + sentMessages[ROUTER_DOWN]);
      System.out.println("ROUTER_DOWN received: " + receivedMessages[ROUTER_DOWN]);
      System.out.println("HEARTBEAT sent: " + sentMessages[HEARTBEAT]);
      System.out.println("HEARTBEAT received: " + receivedMessages[HEARTBEAT]);
      System.out.println("HEARTBEAT_ACK sent: " + sentMessages[HEARTBEAT_ACK]);
      System.out.println("HEARTBEAT_ACK received: " + receivedMessages[HEARTBEAT_ACK]);
    }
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
            if (command.equals("detect") || command.startsWith("detect ")) {
              // detect [destination IP]
              String[] cmdLine = command.split(" ");
              // deal with missing arguments here
              if (cmdLine.length >= 2) {
                processDetect(cmdLine[1]);
              } else {
                System.out.println("Usage: detect [destination IP]");
              }
            } else if (command.trim().matches("disconnect(?:\\s.*)?")) {
              String[] cmdLine = command.trim().split("\\s+");
              if (cmdLine.length != 2) {
                System.out.println("Usage: disconnect [Port Number]");
              } else {
                try {
                  processDisconnect(Short.parseShort(cmdLine[1]));
                } catch (NumberFormatException e) {
                  System.out.println("Usage: disconnect [Port Number] (0-3)");
                }
              }
            } else if (command.startsWith("quit")) {
              processQuit();
              System.exit(0);
              break;
            } else if ( command.equals("attach") || command.startsWith("attach ")) {
              String[] cmdLine = command.split(" ");
              // deal with missing arguments here
              if (cmdLine.length >= 5) {
                processAttach(cmdLine[1], Short.parseShort(cmdLine[2]),
                      cmdLine[3], Short.parseShort(cmdLine[4]), false);
              } else {
                System.out.println("Usage: attach [Process IP] [Process Port] [IP Address] [Link Weight]");
              }
            } else if (command.equals("start")) {
              processStart();
            } else if (command.startsWith("connect ")) { 
              String[] cmdLine = command.split(" ");
              // deal with missing arguments here
              if (cmdLine.length >= 5) {
                processConnect(cmdLine[1], Short.parseShort(cmdLine[2]),
                      cmdLine[3], Short.parseShort(cmdLine[4]));
              } else {
                System.out.println("Usage: connect [Process IP] [Process Port] [IP Address] [Link Weight]");
              }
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
                System.out.println("Usage: update [port number] [new weight]");
              }
            } else if (command.equals("stats")) {
              processStats();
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
