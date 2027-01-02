package org.openmetadata.service.search.vector;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;

/**
 * A {@link ChildChunkAccessRefresh} for tests outside this package that runs on the caller's thread
 * and its lanes inline, reads entities through {@code loader} and hands what it would write over
 * the chunks to {@code written}. It lists no children.
 */
public final class InlineChildChunkAccessRefresh {
  private InlineChildChunkAccessRefresh() {}

  public static ChildChunkAccessRefresh failingListing(final Executor executor) {
    final VectorIndexService service = Mockito.mock(VectorIndexService.class);
    Mockito.when(
            service.executeGenericRequest(
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString()))
        .thenThrow(new IllegalStateException("listing failed"));
    return new ChildChunkAccessRefresh(
        () -> service,
        new ScrolledChildPages(() -> service),
        (entities, operation, work) -> CompletableFuture.completedFuture(null),
        (type, ids) -> List.of(),
        executor);
  }

  /** A refresh that runs its changes on {@code executor} and lists no child, so each one ends. */
  public static ChildChunkAccessRefresh listingNothing(final Executor executor) {
    return new ChildChunkAccessRefresh(
        () -> Mockito.mock(VectorIndexService.class),
        (children, size, page) -> {},
        (entities, operation, work) -> CompletableFuture.completedFuture(null),
        (type, ids) -> List.of(),
        executor);
  }

  public static ChildChunkAccessRefresh recording(
      BiFunction<String, List<UUID>, List<? extends EntityInterface<?>>> loader,
      Consumer<List<? extends EntityInterface<?>>> written) {
    VectorIndexService service = Mockito.mock(VectorIndexService.class);
    Mockito.when(service.refreshChunkAccess(Mockito.anyList(), Mockito.any(Function.class)))
        .thenAnswer(
            call -> {
              Function<List<UUID>, List<? extends EntityInterface<?>>> read = call.getArgument(1);
              List<? extends EntityInterface<?>> entities = read.apply(call.getArgument(0));
              written.accept(entities);
              return new VectorIndexService.ChunkAccessRefresh(entities.size(), entities.size());
            });
    return new ChildChunkAccessRefresh(
        () -> service,
        (children, size, page) -> {},
        (entities, operation, work) -> {
          work.accept(entities);
          return CompletableFuture.completedFuture(null);
        },
        loader::apply,
        Runnable::run);
  }

  /** A refresh whose queue has no room: every scheduled change is rejected, so none ever runs. */
  public static ChildChunkAccessRefresh withFullQueue() {
    return new ChildChunkAccessRefresh(
        () -> Mockito.mock(VectorIndexService.class),
        (children, size, page) -> {},
        (entities, operation, work) -> CompletableFuture.completedFuture(null),
        (type, ids) -> List.of(),
        work -> {
          throw new java.util.concurrent.RejectedExecutionException("queue full");
        });
  }
}
