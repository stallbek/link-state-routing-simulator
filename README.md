# Link-State Routing Simulator

A Java simulator for exploring how routers discover neighbors, exchange topology updates, and compute routes. Each router runs as its own process on localhost, so you can change a link and watch the network converge from separate terminals.

McGill University · COMP 535 Computer Networks · Jeanette Hu and Stalbek Ulanbek uulu

## What to look for

| Mechanism | What the simulator shows |
| --- | --- |
| Neighbor discovery | A HELLO exchange establishes a two-way adjacency. Link slots are reserved while an outgoing attachment is pending. |
| Topology propagation | Routers share link-state advertisements and propagate updates when their databases change. |
| Routing and forwarding | Dijkstra's algorithm selects a minimum-cost path. Application messages use its next hop. |
| Failure handling | Graceful link and router notifications, plus heartbeat timeouts, trigger adjacency cleanup and a topology update. |

## Build

With a JDK and Maven installed, run these commands from the repository root:

```sh
cd comp535_sketch_code
mvn package assembly:single
```

## Demo: Watch a route change

From `comp535_sketch_code`, open three terminals. Run one command in each:

```sh
java -jar target/COMP535-1.0-SNAPSHOT-jar-with-dependencies.jar conf/router1.conf
java -jar target/COMP535-1.0-SNAPSHOT-jar-with-dependencies.jar conf/router2.conf
java -jar target/COMP535-1.0-SNAPSHOT-jar-with-dependencies.jar conf/router3.conf
```

Run `start` at each router prompt. Then establish this topology:

```text
R1 (192.168.1.1) ---2--- R2 (192.168.1.100) ---3--- R3 (192.168.2.1)
        └-------------------------- 9 ----------------------┘
```

| Router | Commands, in order |
| --- | --- |
| R1 | `connect 127.0.0.1 20002 192.168.1.100 2` |
| R2 | `connect 127.0.0.1 20003 192.168.2.1 3` |
| R1 | `connect 127.0.0.1 20003 192.168.2.1 9`, then `detect 192.168.2.1` |
| R1 | `send 192.168.2.1 hello from R1`, then `stats` |
| R2 | `quit` |
| R1 | `detect 192.168.2.1` again after the topology update |

The first lookup takes the path through R2 with total cost **5**. R3 receives the application message. After R2 quits, the second lookup uses the direct link with cost **9**. To demonstrate heartbeat recovery, repeat the setup and terminate R2 instead of entering `quit`. The route changes after three consecutive failed probes. Enter `quit` in the remaining terminals when finished.

## Implementation

- [Router](comp535_sketch_code/src/main/java/socs/network/node/Router.java) handles the command interface, adjacency state, socket messages, and forwarding.
- [LinkStateDatabase](comp535_sketch_code/src/main/java/socs/network/node/LinkStateDatabase.java) tracks advertisements and computes paths. Route lookup holds the database lock across path selection and weight lookup so both use the same topology.
- [HeartbeatMonitor](comp535_sketch_code/src/main/java/socs/network/node/HeartbeatMonitor.java) schedules probes independently. Graceful notices and heartbeat failures share the same link cleanup path.

Stalbek implemented the HELLO/start flow, link-state update propagation, protocol statistics, and disconnect/quit lifecycle. Jeanette implemented shortest-path computation, application message forwarding, and the connect/update commands. The sample configurations keep transport traffic on loopback and assign separate simulated IPs to the routers.
