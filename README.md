# COMP535PA

## PA1
### Group 6
Jeanette Hu

Stalbek Ulanbek uulu

### Implementation Decision:
- The process IP is always 127.0.0.1 in .conf because all routers run on one machine. If we need to ever run routers on different computers, that value would become each machine's real IP.
- Since we need to tell the difference bewteen an attach request and an attach reply, we extended sospfType.
- When we are sending the attach message, we also need to tell the receiver the weight and if the attach is rejected/accepted info. Therefore, we decided to create two new fields, short weight and boolean accepted inside SOSPFPacket.




### Note for the graders:
- A java short only goes up to 32767, therefore ``` attach 127.0.0.1 50000 ``` would crash terminal() with a NumberFormatException. ``` getShort() ``` won't crash on a number bigger than 32768, but it will silently wrap around to a negative number, which will lead to a failure to bind of our ServerSocket. So please use ports below 32768.
- When a user prompt appears while the user is halfway through typing a command, the line they finish typing becomes the "answer" for the Y/N question. It isn't Y, so it counts as a rejection. This is a consequence of sharing one keyboard between two purposes.



## PA2

Stalbek: LSAUPDATES and related helper methods, and stats command.
Jeanette: Shortest Path Computation and Application Message Forwarding.

### PA1 Feedback Addressing:
- Based on TA's feedback on PA1, "if router A sends attach to router B, and even though router B accepts, router A can fail to allocate a link for router B because router A no longer has an available port." We decided to add another layer of check when the router is searching for a free port. Originally, we say a port is a free port if it's null. Now, the port is only free if it's not filled AND not reserved. This is because, as mentioned in the feedback, we want to reserve the port for the entire duration of the attach so that there are no race conditions. Now, if router A sends attach to router B, A would reserve a non-filled port (if it can find one) for B before A actually sends the request (while preparing for the request). In that way, if B accepts, A would definitely have a port ready to store its link to B. The reservation is then safely released on every outcome (reject, error, or success) in a finally block, so a failed attach never leaves a port stuck.
- We also noticed another phenomenon. Router C's attach request arrives while B's user is answering A. It passes B's free-port check, then waits on promptLock. B's user accepts A, which uses B's last port. C's prompt then appears. B's user types Y, but C is rejected with “no free port.” This is still correct and consistent because B rejects, C stores nothing, and both agree there's no link (but it might be a bit user-unfriendly). The reservation doesn't fix this, because we only put a reservation around A's wait, not around B's prompt. We chose not to reserve on B's side, because the port would be held while waiting for a person to answer, and other requests would be turned away even if the user ends up saying N. 


### Implementation Decision:

- The Dijkstra Algorithm function "getShortestPath" is synchronized and finding the shortest path is wrapped entirely inside synchronized in processDetect because we want to make sure that an LSAUPDATE arriving mid-detect wouldn't change the database between computing the path and reading its weights.
- Returning a list of strings (routers) rather than a single string for the shortest path makes more sense to us, so we changed the output format of "getShortestPath".



### Note for the graders:

- The Javadocs on processSend and handleApplicationMessage use slightly different wording for what to print from the PA2 PDF. We decided to follow the PDF instead of the Javadocs (we updated the Javadocs). Extra note: "Next hop: ..." is also printed on the source router's terminal. This is not required but we think it's nice to have it. When sending a message, if there's no path, we will print "Path not found", which is not stated in the PDF but we think it's nice to have it. When sending a message to the self-router, it is auto-rejected and prints a message "Cannot send to yourself", which is not stated in the PDF but we think it's nice to have it.
- sospfType:
  HELLO = 0;
  LSAUPDATE = 1;
  APPLICATION_MESSAGE = 2;
  ATTACH_REQUEST = 3;
  ATTACH_REPLY = 4;



## PA3

### Collaboration:
We divided the work by command: Stalbek implemented disconnect and quit; Jeanette implemented connect and update.

### PA2 Feedback Addressing:
No feedback yet.

### Implementation Decision:
- Removed private void updateWeight(String processIP, short processPort, String simulatedIP, short weight) from Router.java. Added a synchronized boolean updateLocalLinkWeight(String neighborIP, int newWeight) in LinkStateDatabase.java. This is because we want to keep the pattern of "only LSDB methods modify the LSA", not scattered through Router.java.


- Disconnect, graceful notifications, and heartbeat failures share the same cleanup helper. It removes the link, frees the port, updates the local LSA, and prevents duplicate removals.
- Quit saves its neighbors before clearing links, sends the final LSAUPDATE and ROUTER_DOWN notifications, then closes the listener and exits. A shutdown flag prevents new links during cleanup.
- Heartbeat scheduling is kept in a separate HeartbeatMonitor class. Four daemon workers check neighbors independently; monitoring stops on link removal or quit.
- Failure detection combines LINK_DOWN/ROUTER_DOWN notifications with heartbeats for unexpected crashes. Probes begin after two seconds and repeat two seconds after completion, with one-second connection/read timeouts. Three consecutive failures remove the link; a valid acknowledgment resets the counter. Heartbeats do not change HELLO state.
- A restarted router keeps its current links and reissues its LSA above retained old sequence numbers. After old adjacency cleanup, reconnect manually using attach/start or start/connect with the same simulated IP.

### Note for the graders:
- sospfType:
  HELLO = 0;
  LSAUPDATE = 1;
  APPLICATION_MESSAGE = 2;
  ATTACH_REQUEST = 3;
  ATTACH_REPLY = 4;
  WEIGHT_UPDATE = 5;
  LINK_DOWN = 6;
  ROUTER_DOWN = 7;
  HEARTBEAT = 8;
  HEARTBEAT_ACK = 9;

- If the WEIGHT_UPDATE socket failed to send, the two endpoints end up with different weights. This only happens if the neighbor is unreachable, in which case failure detection will remove the link anyway, so it's reasonable to accept.


