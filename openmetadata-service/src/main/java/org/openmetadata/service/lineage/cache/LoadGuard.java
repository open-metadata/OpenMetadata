package org.openmetadata.service.lineage.cache;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Keeps a value out of a cache when what it was read from changed while it was being read. Without
 * this a slow read could put back what a change had just dropped.
 */
public final class LoadGuard {
  /** One read that is under way, and what changed since it started. */
  public final class Load {
    private final Set<Integer> changed = new HashSet<>();
    private boolean everythingChanged;

    /** Keeps those of {@code nodeKeys} that did not change, and ends the read. */
    void keep(final Collection<Integer> nodeKeys, final Consumer<Integer> put) {
      synchronized (LoadGuard.this) {
        underWay.remove(this);
        if (!everythingChanged) {
          nodeKeys.stream().filter(node -> !changed.contains(node)).forEach(put);
        }
      }
    }
  }

  private final Set<Load> underWay = new HashSet<>();

  synchronized Load start() {
    final Load load = new Load();
    underWay.add(load);
    return load;
  }

  /** Runs {@code drop} so that no read under way puts back what it drops. */
  synchronized void changed(final Set<Integer> nodeKeys, final Runnable drop) {
    underWay.forEach(load -> load.changed.addAll(nodeKeys));
    drop.run();
  }

  synchronized void everythingChanged(final Runnable drop) {
    underWay.forEach(load -> load.everythingChanged = true);
    drop.run();
  }
}
