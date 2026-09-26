package socs.network.node;

public class Link {

  RouterDescription router1; // source
  RouterDescription router2; // target
  short weight;

  public Link(RouterDescription r1, RouterDescription r2) {
    router1 = r1;
    router2 = r2;
  }
}
