package socs.network.node;

import socs.network.message.LSA;
import socs.network.message.LinkDescription;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

public class LinkStateDatabase {

  //linkID => LSAInstance
  HashMap<String, LSA> _store = new HashMap<String, LSA>();

  private RouterDescription rd = null;

  public LinkStateDatabase(RouterDescription routerDescription) {
    rd = routerDescription;
    LSA l = initLinkStateDatabase();
    _store.put(l.linkStateID, l);
  }

  /**
   * return the shortest path from this router to the destination with the given IP address
   * <p/>
   * This method should use Dijkstra's algorithm with link weights (not hop count) to find the shortest path.
   * The weights are stored in the weight field of LinkDescription objects in the LSA entries.
   * <p/>
   * @param destinationIP the simulated IP address of the destination router
   * @return the shortest path as a list of simulated IPs, in order, including both ends, 
   *          or an empty list if no path exists. A one-element list if the destination is this router.
   */
  synchronized List<String> getShortestPath(String destinationIP) {
    //TODO: PA2
    List<String> outputPath = new ArrayList<String>();
    // distance so far (best known total weight from the source to each router)
    HashMap<String, Integer> distanceSoFar = new HashMap<>();
    // prev routers for building the path: router -> its prev
    HashMap<String, String> prevRouters = new HashMap<>();
    // "settled" set of routers
    HashSet<String> settledRouters = new HashSet<>();

    // add the source. the source's distance is 0. nothing is settled
    String sourceIP = rd.simulatedIPAddress;
    distanceSoFar.put(sourceIP, 0);

    while(true) {
      // reset the best router and best distance
      String bestRouter = null;
      int bestRouterDistance = Integer.MAX_VALUE;
      // for each router in the distance map, skip if it's settled, replace the best if it's closer
      for (String router : distanceSoFar.keySet()) {
        if (settledRouters.contains(router)) {
          continue;
        }
        int dist = distanceSoFar.get(router);
        if (dist < bestRouterDistance) {
          bestRouterDistance = dist;
          bestRouter = router;
        }
      }
      // if no best was found, break; 
      if (bestRouter == null) {
        break;
      } 
      // otw, add it to the settled set, break if it's dest
      settledRouters.add(bestRouter);
      if (bestRouter.equals(destinationIP)) {
        break;
      }
      // explore neighbors (bestRouter is guaranteed to be non-null now)
      LSA bestLSA = _store.get(bestRouter);
      // if router's own LSA hasn't arrived yet, no links to explore
      if (bestLSA == null) {
        continue;
      }
      for (LinkDescription neighborLd : bestLSA.links) {
        String neighborIP = neighborLd.linkID;
        // skip self-link
        if (neighborIP.equals(bestRouter)) {
          continue;
        }
        // skip settled neighbors
        if (settledRouters.contains(neighborIP)) {
          continue;
        }
        int candidateDist = bestRouterDistance + neighborLd.weight;
        // compare and update
        // if neighbor has no dist yet OR candidate is smaller than its curr dist
        Integer neighborDist = distanceSoFar.get(neighborIP);
        if (neighborDist == null || candidateDist < neighborDist) {
          distanceSoFar.put(neighborIP, candidateDist);
          // put into prev router map for that neighbor
          prevRouters.put(neighborIP, bestRouter);
        }
      }
    }

    // build the path
    // if the dest never got a distance, return the empty list
    if (!distanceSoFar.containsKey(destinationIP)) {
      return outputPath;
    } 
    // otw, start at the dest and follow the prev router entries back to the source
    String currentIP = destinationIP;
    while (currentIP != null) { // the prev of sourceIP is null
      outputPath.add(currentIP);
      // step back to the previous router
      currentIP = prevRouters.get(currentIP);
    }
    // then reverse the result(since we collect it backwards)
    Collections.reverse(outputPath);

    return outputPath;
  }

  // given two routers, look in the first one's LSA for the link whose linkID is the second one, 
  // and return its weight.
  // return -1 if no such link or the first router has no LSA
  synchronized int lookUpWeight(String fromIP, String toIP) {
    LSA fromLSA = _store.get(fromIP);
    if (fromLSA == null) {
      return -1;
    } 

    for (LinkDescription ld: fromLSA.links) {
      if (ld.linkID.equals(toIP)) {
        return ld.weight;
      }
    }
    return -1;
  }

  //initialize the linkstate database by adding an entry about the router itself
  private LSA initLinkStateDatabase() {
    LSA lsa = new LSA();
    lsa.linkStateID = rd.simulatedIPAddress;
    lsa.lsaSeqNumber = Integer.MIN_VALUE;
    LinkDescription ld = new LinkDescription();
    ld.linkID = rd.simulatedIPAddress;
    ld.portNum = -1;
    ld.tosMetrics = 0; // ignore
    ld.weight = 0; //self-link has weight 0
    lsa.links.add(ld);
    return lsa;
  }


  public String toString() {
    StringBuilder sb = new StringBuilder();
    for (LSA lsa: _store.values()) {
      sb.append(lsa.linkStateID).append("(" + lsa.lsaSeqNumber + ")").append(":\t");
      for (LinkDescription ld : lsa.links) {
        sb.append(ld.linkID).append(",").append(ld.portNum).append(",").
                append(ld.weight).append("\t");
      }
      sb.append("\n");
    }
    return sb.toString();
  }

}
