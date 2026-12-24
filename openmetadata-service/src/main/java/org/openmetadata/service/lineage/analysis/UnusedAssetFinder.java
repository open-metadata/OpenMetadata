package org.openmetadata.service.lineage.analysis;

import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.api.lineage.UnusedAssets;
import org.openmetadata.schema.api.lineage.UnusedAssetsRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.read.DirectLineageCounts;
import org.openmetadata.service.search.lineage.LineageDocuments;
import org.openmetadata.service.security.AuthorizationException;

/** Looks inside a schema, database or service for assets that nothing seems to need. */
public final class UnusedAssetFinder {
  /** What one search returns. */
  private static final int MOST_LOOKED_AT = 10_000;

  private static final String FQN = "fullyQualifiedName";
  private static final String OF_TYPE = "{\"query\":{\"term\":{\"entityType\":\"%s\"}}}";
  private static final String OF_TYPE_AND_USED =
      "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"entityType\":\"%s\"}},"
          + "{\"range\":{\"usageSummary.monthlyStats.count\":{\"gt\":0}}}]}}}";

  private final LineageDocuments documents;
  private final DirectLineageCounts counts;
  private final Function<List<EntityReference>, Set<UUID>> hiddenFrom;

  UnusedAssetFinder(
      final LineageDocuments documents,
      final DirectLineageCounts counts,
      final Function<List<EntityReference>, Set<UUID>> hiddenFrom) {
    this.documents = documents;
    this.counts = counts;
    this.hiddenFrom = hiddenFrom;
  }

  public UnusedAssets find(final UnusedAssetsRequest request) throws IOException {
    final String type = request.getEntityType();
    final Set<UUID> inside = inside(request.getWithin());
    final Set<UUID> used = matching(inside, OF_TYPE_AND_USED, type);
    final Set<UUID> unused = matching(inside, OF_TYPE, type);
    unused.removeAll(used);
    // Counted for everyone: a dependant the caller cannot see is a reason to keep the asset.
    counts.of(unused).entrySet().stream()
        .filter(asset -> asset.getValue().downstream() > 0)
        .map(Map.Entry::getKey)
        .forEach(unused::remove);
    final List<UUID> sorted = visibleByName(unused, type);
    return new UnusedAssets()
        .withTotal(sorted.size())
        .withComplete(inside.size() < MOST_LOOKED_AT)
        .withUsageKnown(!used.isEmpty())
        .withData(
            page(sorted.stream().skip(request.getOffset()).limit(request.getLimit()).toList()));
  }

  private Set<UUID> matching(final Set<UUID> assets, final String filter, final String type)
      throws IOException {
    return assets.isEmpty()
        ? new HashSet<>()
        : new HashSet<>(documents.matching(assets, filter.formatted(type)));
  }

  private Set<UUID> inside(final LineageRoot container) throws IOException {
    final EntityReference found = QuestionReader.reference(container, Include.NON_DELETED);
    if (!hiddenFrom.apply(List.of(found)).isEmpty()) {
      throw new AuthorizationException("You may not view " + found.getFullyQualifiedName());
    }
    // By id: a name over 256 characters is not indexed as a whole.
    return documents.withValue(fieldOf(found.getType()) + ".id", found.getId().toString());
  }

  private static String fieldOf(final String containerType) {
    final String field =
        switch (containerType) {
          case Entity.DATABASE, Entity.DATABASE_SCHEMA -> containerType;
          default -> Entity.getServiceEntityTypes().contains(containerType) ? "service" : null;
        };
    if (field == null) {
      throw new BadRequestException("Look inside a schema, a database or a service");
    }
    return field;
  }

  private List<UUID> visibleByName(final Set<UUID> assets, final String type) throws IOException {
    final Map<UUID, String> names = new HashMap<>();
    documents
        .documents(assets, Set.of("id", FQN))
        .forEach((id, asset) -> names.put(id, String.valueOf(asset.get(FQN))));
    final Set<UUID> hidden =
        hiddenFrom.apply(
            names.entrySet().stream()
                .map(
                    asset ->
                        new EntityReference()
                            .withId(asset.getKey())
                            .withType(type)
                            .withFullyQualifiedName(asset.getValue()))
                .toList());
    return names.entrySet().stream()
        .filter(asset -> !hidden.contains(asset.getKey()))
        .sorted(Map.Entry.comparingByValue())
        .map(Map.Entry::getKey)
        .toList();
  }

  private List<Map<String, Object>> page(final List<UUID> assets) throws IOException {
    final Map<UUID, Map<String, Object>> read =
        documents.documents(assets, AnswerWriter.ROW_FIELDS);
    return assets.stream().map(read::get).toList();
  }
}
