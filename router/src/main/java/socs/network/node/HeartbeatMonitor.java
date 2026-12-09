package socs.network.node;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Schedules independent probes, router owns protocol and adjacency changes. */
final class HeartbeatMonitor implements AutoCloseable {
  private final ScheduledThreadPoolExecutor workers;
  private final Map<Link, Watch> watches = new IdentityHashMap<>();
  private final Predicate<Link> probe;
  private final Consumer<Link> failed;
  private final long delayMillis;
  private final int failureLimit;
  private boolean closed;

  private static final class Watch {
    int failures;
    ScheduledFuture<?> task;
  }

  HeartbeatMonitor(Predicate<Link> probe, Consumer<Link> failed) {
    this(probe, failed, 2000, 3);
  }

  // Timing injection keeps scheduler tests short without changing demo defaults
  HeartbeatMonitor(Predicate<Link> probe, Consumer<Link> failed,
                   long delayMillis, int failureLimit) {
    this.probe = probe;
    this.failed = failed;
    this.delayMillis = delayMillis;
    this.failureLimit = failureLimit;
    workers = new ScheduledThreadPoolExecutor(4, runnable -> {
      Thread thread = new Thread(runnable, "router-heartbeat");
      thread.setDaemon(true);
      return thread;
    });
    workers.setRemoveOnCancelPolicy(true);
  }

  synchronized void watch(Link link) {
    if (closed || watches.containsKey(link)) return;
    Watch watch = new Watch();
    watches.put(link, watch);
    watch.task = workers.scheduleWithFixedDelay(() -> check(link, watch),
        delayMillis, delayMillis, TimeUnit.MILLISECONDS);
  }

  private void check(Link link, Watch watch) {
    boolean healthy;
    try {
      healthy = probe.test(link);
    } catch (RuntimeException e) {
      System.err.println("Unexpected heartbeat probe error for " + link.router2.simulatedIPAddress);
      e.printStackTrace(System.err);
      healthy = false;
    }
    synchronized (this) {
      if (closed || watches.get(link) != watch) return;
      watch.failures = healthy ? 0 : watch.failures + 1;
      if (watch.failures < failureLimit) return;
      unwatch(link);
    }
    // Never call Router while holding the monitor lock
    failed.accept(link);
  }

  synchronized void unwatch(Link link) {
    Watch watch = watches.remove(link);
    if (watch != null) watch.task.cancel(false);
  }

  @Override public synchronized void close() {
    if (closed) return;
    closed = true;
    for (Watch watch : watches.values()) watch.task.cancel(false);
    watches.clear();
    workers.shutdownNow();
  }
}
