package org.openmetadata.service.lineage.analysis;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.ImpactOwner;
import org.openmetadata.schema.api.lineage.ImpactOwners;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.lineage.LineageDocuments;

/** Counts the affected assets of each owner, for whoever wants to tell them. */
public final class OwnerCounter {
  private final LineageAnalysis analysis;
  private final LineageDocuments documents;

  OwnerCounter(final LineageAnalysis analysis, final LineageDocuments documents) {
    this.analysis = analysis;
    this.documents = documents;
  }

  public ImpactOwners ownersOf(final LineageQuery query) throws IOException {
    final Impact impact = analysis.find(query, new StepTimer()).matching();
    final Set<UUID> assets = ImpactMatcher.byId(impact).keySet();
    final Map<UUID, ImpactOwner> owners = new HashMap<>();
    int owned = 0;
    for (final Map<String, Object> asset :
        documents.documents(assets, Set.of("id", Entity.FIELD_OWNERS)).values()) {
      final List<EntityReference> own = ownersIn(asset);
      own.forEach(owner -> count(owner, owners));
      owned += own.isEmpty() ? 0 : 1;
    }
    return new ImpactOwners()
        .withData(
            owners.values().stream()
                .sorted(
                    Comparator.comparing(ImpactOwner::getAssets)
                        .reversed()
                        .thenComparing(owner -> owner.getOwner().getName()))
                .toList())
        .withWithoutOwner(assets.size() - owned);
  }

  private static List<EntityReference> ownersIn(final Map<String, Object> asset) {
    return asset.get(Entity.FIELD_OWNERS) instanceof List<?> owners
        ? JsonUtils.convertObjects(owners, EntityReference.class)
        : List.of();
  }

  private static void count(final EntityReference owner, final Map<UUID, ImpactOwner> owners) {
    final ImpactOwner counted =
        owners.computeIfAbsent(
            owner.getId(), id -> new ImpactOwner().withOwner(owner).withAssets(0));
    counted.setAssets(counted.getAssets() + 1);
  }
}
