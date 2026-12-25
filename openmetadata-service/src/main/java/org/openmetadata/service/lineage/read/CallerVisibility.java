package org.openmetadata.service.lineage.read;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.store.LineageNodeStore;

/**
 * What one caller may see of a lineage. {@code hiddenFrom} names those of some assets the caller may
 * not view; for an admin it names none, without looking.
 */
public final class CallerVisibility implements WalkVisibility {
  private final LineageNodeStore nodes;
  private final boolean includeDeleted;
  private final Function<List<EntityReference>, Set<UUID>> hiddenFrom;

  public CallerVisibility(
      final LineageNodeStore nodes,
      final boolean includeDeleted,
      final Function<List<EntityReference>, Set<UUID>> hiddenFrom) {
    this.nodes = nodes;
    this.includeDeleted = includeDeleted;
    this.hiddenFrom = hiddenFrom;
  }

  @Override
  public Seen among(final Collection<Integer> nodeKeys) {
    final List<LineageNode> present =
        nodes.read(nodeKeys).values().stream()
            .filter(node -> includeDeleted || !node.deleted())
            .toList();
    final Set<UUID> hidden =
        present.isEmpty()
            ? Set.of()
            : hiddenFrom.apply(present.stream().map(LineageNode::reference).toList());
    final Map<Integer, LineageNode> visible =
        present.stream()
            .filter(node -> !hidden.contains(node.entityId()))
            .collect(toMap(LineageNode::nodeKey, identity()));
    return new Seen(visible, present.size() - visible.size());
  }
}
