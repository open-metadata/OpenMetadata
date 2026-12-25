package org.openmetadata.service.search.lineage;

import static java.util.stream.Collectors.toSet;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.type.EntityReference;

/**
 * The assets one caller may not view, for one question. Where a policy depends on the asset, each
 * one is loaded with its tags to decide, and a question can come across it several times: it is
 * decided once.
 */
final class HiddenAssets implements Function<List<EntityReference>, Set<UUID>> {
  private final Function<List<EntityReference>, Set<UUID>> decide;
  private final Map<UUID, Boolean> hidden = new HashMap<>();

  HiddenAssets(final Function<List<EntityReference>, Set<UUID>> decide) {
    this.decide = decide;
  }

  @Override
  public Set<UUID> apply(final List<EntityReference> assets) {
    final List<EntityReference> undecided =
        assets.stream().filter(asset -> !hidden.containsKey(asset.getId())).toList();
    if (!undecided.isEmpty()) {
      final Set<UUID> found = decide.apply(undecided);
      undecided.forEach(asset -> hidden.put(asset.getId(), found.contains(asset.getId())));
    }
    return assets.stream().map(EntityReference::getId).filter(hidden::get).collect(toSet());
  }
}
