package org.openmetadata.service.lineage.analysis;

import java.util.Map;
import java.util.Optional;
import org.openmetadata.schema.api.lineage.ImpactGroup;

/** The search field that holds each property assets can be counted by. */
final class GroupField {
  private static final Map<ImpactGroup, String> FIELDS =
      Map.ofEntries(
          Map.entry(ImpactGroup.ENTITY_TYPE, "entityType"),
          Map.entry(ImpactGroup.OWNER, "ownerDisplayName"),
          Map.entry(ImpactGroup.DOMAIN, "domains.displayName.keyword"),
          Map.entry(ImpactGroup.DATA_PRODUCT, "dataProducts.displayName.keyword"),
          Map.entry(ImpactGroup.SERVICE, "service.displayName.keyword"),
          Map.entry(ImpactGroup.SERVICE_TYPE, "serviceType"),
          Map.entry(ImpactGroup.DATABASE, "database.displayName.keyword"),
          Map.entry(ImpactGroup.DATABASE_SCHEMA, "databaseSchema.displayName.keyword"),
          Map.entry(ImpactGroup.TIER, "tier.tagFQN"),
          Map.entry(ImpactGroup.TAG, "tags.tagFQN"),
          Map.entry(ImpactGroup.CERTIFICATION, "certification.tagLabel.tagFQN"),
          Map.entry(ImpactGroup.GLOSSARY_TERM, "glossaryTags"));

  private GroupField() {}

  /** Empty for what the analysis itself knows, such as the depth. */
  static Optional<String> of(final ImpactGroup group) {
    return Optional.ofNullable(FIELDS.get(group));
  }
}
