package socs.network.node;

public class RouterDescription {
  //used to socket communication
  // the real socket address the router listens on
  String processIPAddress;
  short processPortNumber;
  //used to identify the router in the simulated network space
  String simulatedIPAddress;
  //status of the router
  RouterStatus status;
}
