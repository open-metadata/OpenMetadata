package org.openmetadata.service.lineage.analysis;

import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.util.HashMap;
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
  private static final String OF_TYPE = "{\"query\":{\"term\":{\"entityType\":\"%s\"}}}";
  private static final String USED =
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
    final Map<UUID, String> inside = inside(request.getWithin(), type);
    final Set<UUID> used =
        inside.isEmpty() ? Set.of() : documents.matching(inside.keySet(), USED.formatted(type));
    final Map<UUID, String> unused = new HashMap<>(inside);
    unused.keySet().removeAll(used);
    // Counted for everyone: a dependant the caller cannot see is a reason to keep the asset.
    counts.of(Set.copyOf(unused.keySet())).entrySet().stream()
        .filter(asset -> asset.getValue().downstream() > 0)
        .map(Map.Entry::getKey)
        .forEach(unused::remove);
    final List<UUID> sorted = visibleByName(unused, type);
    return new UnusedAssets()
        .withTotal(sorted.size())
        .withComplete(inside.size() < LineageDocuments.MOST_FOUND)
        .withUsageKnown(!used.isEmpty())
        .withData(
            page(sorted.stream().skip(request.getOffset()).limit(request.getLimit()).toList()));
  }

  private Map<UUID, String> inside(final LineageRoot container, final String type)
      throws IOException {
    final EntityReference found = QuestionReader.reference(container, Include.NON_DELETED);
    if (!hiddenFrom.apply(List.of(found)).isEmpty()) {
      throw new AuthorizationException("You may not view " + found.getFullyQualifiedName());
    }
    // By id: a name over 256 characters is not indexed as a whole.
    return documents.withValue(
        fieldOf(found.getType()) + ".id", found.getId().toString(), OF_TYPE.formatted(type));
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

  private List<UUID> visibleByName(final Map<UUID, String> names, final String type) {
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
