package socs.network.node;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import socs.network.message.LSA;
import socs.network.message.LinkDescription;

/**
 * TEST ONLY - not part of the submission.
 * Builds the LSDB that R1 would have after sync (the PA2 PDF topology)
 * and checks getShortestPath and lookUpWeight against expected results.
 */
public class ShortestPathTest {

  private static final String R1 = "192.168.1.1";
  private static final String R2 = "192.168.1.2";
  private static final String R3 = "192.168.1.3";
  private static final String R4 = "192.168.1.4";
  private static final String R5 = "192.168.1.5";
  private static final String R6 = "192.168.1.6";
  private static final String R7 = "192.168.1.7";

  public static void main(String[] args) {
    RouterDescription rd = new RouterDescription();
    rd.simulatedIPAddress = R1;
    LinkStateDatabase lsd = new LinkStateDatabase(rd);

    // Every link appears in both routers' LSAs, as it would after sync.
    // R6 is isolated, so it has no LSA anywhere.
    put(lsd, makeLSA(R1, new String[]{R2},         new int[]{2}));
    put(lsd, makeLSA(R2, new String[]{R1, R3, R7}, new int[]{2, 2, 5}));
    put(lsd, makeLSA(R3, new String[]{R2, R4, R7}, new int[]{2, 2, 5}));
    put(lsd, makeLSA(R4, new String[]{R3, R5},     new int[]{2, 2}));
    put(lsd, makeLSA(R5, new String[]{R4, R7},     new int[]{2, 10}));
    put(lsd, makeLSA(R7, new String[]{R2, R3, R5}, new int[]{5, 5, 10}));

    System.out.println("LSDB:\n" + lsd);

    checkPath(lsd, R5, Arrays.asList(R1, R2, R3, R4, R5));
    checkPath(lsd, R7, Arrays.asList(R1, R2, R7));
    checkPath(lsd, R6, Collections.<String>emptyList());
    checkPath(lsd, R1, Arrays.asList(R1));

    checkWeight(lsd, R2, R3, 2);
    checkWeight(lsd, R5, R7, 10);
    checkWeight(lsd, R1, R5, -1); // no direct link
    checkWeight(lsd, R6, R1, -1); // R6 has no LSA
  }

  /** Builds an LSA with a self-link (like initLinkStateDatabase) plus the given links. */
  private static LSA makeLSA(String ip, String[] neighbors, int[] weights) {
    LSA lsa = new LSA();
    lsa.linkStateID = ip;
    lsa.lsaSeqNumber = 0;

    LinkDescription self = new LinkDescription();
    self.linkID = ip;
    self.portNum = -1;
    self.weight = 0;
    lsa.links.add(self);

    for (int i = 0; i < neighbors.length; i++) {
      LinkDescription ld = new LinkDescription();
      ld.linkID = neighbors[i];
      ld.portNum = i;
      ld.weight = weights[i];
      lsa.links.add(ld);
    }
    return lsa;
  }

  private static void put(LinkStateDatabase lsd, LSA lsa) {
    lsd._store.put(lsa.linkStateID, lsa);
  }

  private static void checkPath(LinkStateDatabase lsd, String dest, List<String> expected) {
    List<String> actual = lsd.getShortestPath(dest);
    String result = expected.equals(actual) ? "PASS" : "FAIL";
    System.out.println(result + "  path to " + dest + ": " + actual + "  (expected " + expected + ")");
  }

  private static void checkWeight(LinkStateDatabase lsd, String from, String to, int expected) {
    int actual = lsd.lookUpWeight(from, to);
    String result = (actual == expected) ? "PASS" : "FAIL";
    System.out.println(result + "  weight " + from + " -> " + to + ": " + actual + "  (expected " + expected + ")");
  }
}