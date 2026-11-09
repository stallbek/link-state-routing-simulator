package socs.network.node;

import socs.network.message.LSA;
import socs.network.message.LinkDescription;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Vector;

public class LinkStateDatabase {

  //linkID => LSAInstance
  HashMap<String, LSA> _store = new HashMap<String, LSA>();

  private RouterDescription rd = null;

  public LinkStateDatabase(RouterDescription routerDescription) {
    rd = routerDescription;
    LSA l = initLinkStateDatabase();
    _store.put(l.linkStateID, l);
  }

  // Add a newly established neighbor to this router's own LSA
  // Stalbek
  synchronized void updateLocalLink(Link link) {
    LSA localLSA = _store.get(rd.simulatedIPAddress);
    for (LinkDescription description : localLSA.links) {
      if (description.linkID.equals(link.router2.simulatedIPAddress)) {
        return;
      }
    }

    LinkDescription description = new LinkDescription();
    description.linkID = link.router2.simulatedIPAddress;
    description.portNum = link.router2.processPortNumber;
    description.weight = link.weight;
    localLSA.links.add(description);
    localLSA.lsaSeqNumber++;
  }

  //Stalbek
  // Only the originator changes its own LSA
  synchronized boolean removeLocalLink(String neighborIP) {
    if (rd.simulatedIPAddress.equals(neighborIP)) {
      return false;
    }
    LSA localLSA = _store.get(rd.simulatedIPAddress);
    boolean removed = localLSA.links.removeIf(link -> link.linkID.equals(neighborIP));
    if (removed) {
      localLSA.lsaSeqNumber++;
    }
    return removed;
  }

  // Quit withdraws all advertised adjacencies in one local LSA revision.
  synchronized void removeAllLocalLinks() {
    LSA localLSA = _store.get(rd.simulatedIPAddress);
    if (localLSA.links.removeIf(link -> !rd.simulatedIPAddress.equals(link.linkID))) {
      localLSA.lsaSeqNumber++;
    }
  }

  enum MergeResult { UNCHANGED, REMOTE_CHANGED, LOCAL_REISSUED }

  // Only this router may originate its local links, even after a restart.
  // Stalbek
  synchronized MergeResult mergeLSAs(Vector<LSA> advertisements) {
    MergeResult result = MergeResult.UNCHANGED;
    if (advertisements == null) {
      return result;
    }
    for (LSA incoming : advertisements) {
      LSA current = _store.get(incoming.linkStateID);
      if (rd.simulatedIPAddress.equals(incoming.linkStateID)) {
        if (incoming.lsaSeqNumber > current.lsaSeqNumber
            || (incoming.lsaSeqNumber == current.lsaSeqNumber && !sameLinks(current, incoming))) {
          current.lsaSeqNumber = incoming.lsaSeqNumber + 1;
          result = MergeResult.LOCAL_REISSUED;
        }
        continue;
      }
      if (current == null || incoming.lsaSeqNumber > current.lsaSeqNumber) {
        _store.put(incoming.linkStateID, copyLSA(incoming));
        if (result == MergeResult.UNCHANGED) result = MergeResult.REMOTE_CHANGED;
      }
    }
    return result;
  }

  // Link order is not part of an advertisement's topology.
  private static boolean sameLinks(LSA left, LSA right) {
    List<LinkDescription> unmatched = new ArrayList<>(right.links);
    for (LinkDescription link : left.links) {
      boolean found = false;
      for (int i = 0; i < unmatched.size(); i++) {
        LinkDescription other = unmatched.get(i);
        if (link.linkID.equals(other.linkID) && link.portNum == other.portNum
            && link.weight == other.weight && link.tosMetrics == other.tosMetrics) {
          unmatched.remove(i);
          found = true;
          break;
        }
      }
      if (!found) return false;
    }
    return unmatched.isEmpty();
  }

  // Socket serialization must not race with another thread changing an LSA
  // Stalbek
  synchronized Vector<LSA> getCopy() {
    Vector<LSA> advertisements = new Vector<>();
    for (LSA lsa : _store.values()) {
      advertisements.add(copyLSA(lsa));
    }
    return advertisements;
  }


  // Stalbek
  private static LSA copyLSA(LSA original) {
    LSA copy = new LSA();
    copy.linkStateID = original.linkStateID;
    copy.lsaSeqNumber = original.lsaSeqNumber;
    for (LinkDescription originalLink : original.links) {
      LinkDescription link = new LinkDescription();
      link.linkID = originalLink.linkID;
      link.portNum = originalLink.portNum;
      link.tosMetrics = originalLink.tosMetrics;
      link.weight = originalLink.weight;
      copy.links.add(link);
    }
    return copy;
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
    // PA2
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


  synchronized boolean updateLocalLinkWeight(String neighborIP, int newWeight) {
    // get LSA
    LSA myLsa = _store.get(rd.simulatedIPAddress);
    // loop over its links
    for (LinkDescription ld: myLsa.links) {
      if (ld.linkID.equals(neighborIP)) {
        // check if weight is already newWeight
        if (ld.weight == newWeight) {
          return false;
        }
        // set the new weight
        ld.weight = newWeight;
        // increment lsaSeqNumber
        myLsa.lsaSeqNumber++;
        return true;
      }
    }
    // cannot find neighborIP
    return false;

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


  public synchronized String toString() {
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
