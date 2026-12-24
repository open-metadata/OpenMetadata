package org.openmetadata.service.lineage.read;

import java.util.List;
import java.util.function.LongSupplier;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.store.LineageEdgeStore;

/** Walks a lineage breadth-first, so each asset is found at its shallowest depth. */
public final class LineageWalker {
  private final LineageEdgeStore edgeStore;
  private final LongSupplier nanoClock;

  public LineageWalker(final LineageEdgeStore edgeStore, final LongSupplier nanoClock) {
    this.edgeStore = edgeStore;
    this.nanoClock = nanoClock;
  }

  public Walk walk(final WalkRequest request) {
    final WalkProgress progress = WalkProgress.startingAt(request, nanoClock);
    while (progress.canGoDeeper()) {
      final List<LineageEdge> edges =
          progress.withCarried(
              edgeStore.expand(progress.frontier(), request.direction(), progress.edgesLeft()));
      progress.addHop(edges, request.visibility().among(progress.unseenIn(edges)));
    }
    return progress.toWalk();
  }
}
