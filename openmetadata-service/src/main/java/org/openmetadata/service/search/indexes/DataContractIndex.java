package org.openmetadata.service.search.indexes;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.util.FreshReadScope;

public record DataContractIndex(DataContract dataContract) implements SearchIndex {
  /** Large or free-form contract blocks; indexing them would explode the dynamic mapping. */
  private static final Set<String> EXCLUDED_FIELDS =
      Set.of(
          "schema",
          "semantics",
          "qualityExpectations",
          "odcsQualityRules",
          "odcsElementExtensions",
          "odcsPreservedFields",
          "contractUpdates",
          "sla",
          "security",
          "termsOfUse");

  @Override
  public Object getEntity() {
    return dataContract;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.DATA_CONTRACT;
  }

  @Override
  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    doc.put("entity", getEntityWithDisplayName(dataContract.getEntity()));
    doc.put("testSuite", getEntityWithDisplayName(dataContract.getTestSuite()));
    return doc;
  }

  /**
   * A contract has no domains of its own, so search policies decide it in those of the entity it
   * governs. A contract whose governed entity is gone is not indexed: every domain-only user can
   * find a document without domains
   * (ADR:2026-11-28-data-contract-search-documents-carry-their-governed-entitys-domains).
   */
  @Override
  public Map<String, Object> buildSearchIndexDoc(final DocBuildContext ctx) {
    final Map<String, Object> doc = SearchIndex.super.buildSearchIndexDoc(ctx);
    final List<EntityReference> domains =
        ctx.prefetchedDomains() == null ? readDomains() : ctx.prefetchedDomains();
    doc.put(Entity.FIELD_DOMAINS, getEntitiesWithDisplayName(domains));
    return doc;
  }

  // Bulk sinks build documents on pooled threads, whose request cache can still hold the governed
  // entity as an earlier document read it, before the change this one is built for.
  private List<EntityReference> readDomains() {
    final List<EntityReference> domains;
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      domains = DataContractRepository.getGovernedEntityDomains(dataContract);
    }
    if (domains == null) {
      throw EntityNotFoundException.byMessage(
          String.format(
              "The entity governed by data contract [%s] was not found",
              dataContract.getFullyQualifiedName()));
    }
    return domains;
  }

  /**
   * The domains for each of {@code contracts}, by its id, read together. A contract whose governed
   * entity was not found is left out, and fails when its document is built.
   */
  public static Map<UUID, DocBuildContext> prefetchDomains(
      final List<? extends EntityInterface<?>> contracts) {
    final Map<UUID, DocBuildContext> contexts = new HashMap<>();
    contracts.stream()
        .map(DataContract.class::cast)
        .filter(contract -> DataContractRepository.isSupportedTarget(contract.getEntity()))
        .collect(Collectors.groupingBy(contract -> contract.getEntity().getType()))
        .values()
        .forEach(ofOneType -> contexts.putAll(prefetchDomainsOfOneType(ofOneType)));
    return contexts;
  }

  private static Map<UUID, DocBuildContext> prefetchDomainsOfOneType(
      final List<DataContract> contracts) {
    final List<EntityInterface<?>> governed =
        Entity.getEntities(
            contracts.stream().map(DataContract::getEntity).toList(),
            Entity.FIELD_DOMAINS,
            Include.ALL);
    final Map<UUID, DocBuildContext> byGoverned =
        governed.stream()
            .collect(
                Collectors.toMap(
                    EntityInterface::getId,
                    entity -> DocBuildContext.withDomains(listOrEmpty(entity.getDomains()))));
    return contracts.stream()
        .filter(contract -> byGoverned.containsKey(contract.getEntity().getId()))
        .collect(
            Collectors.toMap(
                DataContract::getId, contract -> byGoverned.get(contract.getEntity().getId())));
  }

  @Override
  public Set<String> getExcludedFields() {
    return EXCLUDED_FIELDS;
  }

  public static Map<String, Float> getFields() {
    return SearchIndex.getDefaultFields();
  }
}
