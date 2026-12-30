/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements. See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License. You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.FIELD_SEPARATOR;
import static org.openmetadata.csv.CsvUtil.addDomains;
import static org.openmetadata.csv.CsvUtil.addEntityReference;
import static org.openmetadata.csv.CsvUtil.addExtension;
import static org.openmetadata.csv.CsvUtil.addField;
import static org.openmetadata.csv.CsvUtil.addOwners;
import static org.openmetadata.csv.CsvUtil.addReviewers;
import static org.openmetadata.csv.CsvUtil.addTagLabels;
import static org.openmetadata.csv.CsvUtil.addTermRelations;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.GLOSSARY;
import static org.openmetadata.service.Entity.GLOSSARY_TERM;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;
import static org.openmetadata.service.util.EntityUtil.compareTagLabel;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import jakarta.json.JsonPatch;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.csv.CsvUtil;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.type.Style;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.glossary.GlossaryPropertyContainers;
import org.openmetadata.service.glossary.GlossaryPropertyGuard;
import org.openmetadata.service.glossary.GlossaryPropertyPatchOperations;
import org.openmetadata.service.glossary.GlossaryPropertyScopeLock;
import org.openmetadata.service.glossary.GlossaryTermPropertyChange;
import org.openmetadata.service.glossary.GlossaryTermPropertyCsv;
import org.openmetadata.service.glossary.GlossaryTermPropertyImpacts;
import org.openmetadata.service.glossary.GlossaryTermPropertyPass;
import org.openmetadata.service.glossary.GlossaryTermPropertyPermissions;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval.Writer;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.ontology.RelationshipTypeResolver;
import org.openmetadata.service.resources.glossary.GlossaryResource;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.PolicyConditionUpdater;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityFieldUtils;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.IntakeFormValidator;

@Slf4j
public class GlossaryRepository extends EntityRepository<Glossary> {
  private static final String PROPERTY_FIELDS = "propertyDefinitions";
  private static final String UPDATE_FIELDS = PROPERTY_FIELDS;
  private static final String PATCH_FIELDS = PROPERTY_FIELDS;
  private final GlossaryPropertyGuard propertyGuard;
  private final GlossaryTermPropertyImpacts propertyImpacts;

  public GlossaryRepository() {
    super(
        GlossaryResource.COLLECTION_PATH,
        Entity.GLOSSARY,
        Glossary.class,
        Entity.getCollectionDAO().glossaryDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS);
    propertyGuard = new GlossaryPropertyGuard(Entity.getCollectionDAO());
    propertyImpacts = new GlossaryTermPropertyImpacts(Entity.getCollectionDAO());
    ResourceRegistry.authorizeFieldByChange(
        Entity.GLOSSARY, GlossaryPropertyPatchOperations.DEFINITIONS_FIELD);
    quoteFqn = true;
    supportsSearch = true;
    renameAllowed = true;
  }

  @Override
  protected JsonPatch patchAsShownTo(
      final Glossary original, final JsonPatch patch, final ChangeActor actor) {
    return GlossaryPropertyContainers.forGlossary(original, patch);
  }

  /**
   * The property operations of the change the patch makes, on top of the operations the request
   * was authorized for by the locations it names
   * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
   */
  @Override
  protected void authorizePatch(
      final Glossary original, final JsonPatch patch, final ChangeActor actor) {
    if (answersForWrite(actor)) {
      authorizePropertyChange(
          actor,
          Entity.GLOSSARY,
          original.getId(),
          GlossaryPropertyPatchOperations.of(original, patch));
    }
  }

  @Override
  protected void authorizeWrite(
      final Glossary original, final Glossary updated, final ChangeActor actor, final Edit edit) {
    if (original == null) {
      authorizeNewDefinitions(actor, Entity.GLOSSARY, updated, updated.getPropertyDefinitions());
    }
  }

  /** Authorizes the property operations a write of a glossary or of one of its terms needs. */
  static void authorizePropertyChange(
      final ChangeActor actor,
      final String entityType,
      final UUID id,
      final Set<MetadataOperation> operations) {
    if (!operations.isEmpty()) {
      authorizeAuthor(
          actor,
          new OperationContext(entityType, operations.toArray(MetadataOperation[]::new)),
          new ResourceContext<>(entityType, id, null, ResourceContextInterface.Operation.PATCH));
    }
  }

  /** A new glossary or term that declares properties needs CreateProperty, as Create is checked. */
  static <T extends EntityInterface<?>> void authorizeNewDefinitions(
      final ChangeActor actor,
      final String entityType,
      final T created,
      final List<GlossaryTermProperty> definitions) {
    if (!nullOrEmpty(definitions)) {
      authorizeAuthor(
          actor,
          new OperationContext(entityType, MetadataOperation.CREATE_PROPERTY),
          new CreateResourceContext<>(entityType, created));
    }
  }

  @Override
  public void setFields(Glossary glossary, Fields fields, RelationIncludes relationIncludes) {
    glossary.setTermCount(
        fields.contains("termCount") ? getTermCount(glossary) : glossary.getTermCount());
    glossary.withUsageCount(
        fields.contains("usageCount") ? getUsageCount(glossary) : glossary.getUsageCount());
  }

  @Override
  public void clearFields(Glossary glossary, Fields fields) {
    glossary.setTermCount(fields.contains("termCount") ? glossary.getTermCount() : null);
    glossary.withUsageCount(fields.contains("usageCount") ? glossary.getUsageCount() : null);
    glossary.setPropertyDefinitions(
        fields.contains("propertyDefinitions") ? glossary.getPropertyDefinitions() : null);
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<Glossary> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    // Call parent method to handle common fields like owners, tags, etc.
    super.setFieldsInBulk(fields, entities);

    // Bulk fetch term counts if needed
    if (fields.contains("termCount")) {
      Map<String, Integer> termCountMap = batchGetTermCounts(entities);
      for (Glossary glossary : entities) {
        glossary.setTermCount(termCountMap.getOrDefault(glossary.getName(), 0));
      }
    }

    // Bulk fetch usage counts if needed
    if (fields.contains("usageCount")) {
      Map<String, Integer> usageCountMap = batchGetUsageCounts(entities);
      for (Glossary glossary : entities) {
        glossary.withUsageCount(usageCountMap.getOrDefault(glossary.getName(), 0));
      }
    }
  }

  private Map<String, Integer> batchGetTermCounts(List<Glossary> glossaries) {
    Map<String, Integer> termCountMap = new HashMap<>();
    for (Glossary glossary : glossaries) {
      int count = daoCollection.glossaryTermDAO().listCount(termCountFilter(glossary));
      termCountMap.put(glossary.getName(), count);
    }
    return termCountMap;
  }

  private Map<String, Integer> batchGetUsageCounts(List<Glossary> glossaries) {
    Map<String, Integer> usageCountMap = new HashMap<>();
    for (Glossary glossary : glossaries) {
      int count =
          daoCollection.tagUsageDAO().getTagCount(TagSource.GLOSSARY.ordinal(), glossary.getName());
      usageCountMap.put(glossary.getName(), count);
    }
    return usageCountMap;
  }

  @Override
  public void prepare(Glossary glossary, boolean update) {
    propertyGuard.checkOnPrepare(glossary);
  }

  public GlossaryTermPropertyImpact getPropertyImpact(UUID glossaryId, String propertyName) {
    Glossary glossary = Entity.getEntity(GLOSSARY, glossaryId, PROPERTY_FIELDS, Include.ALL);
    return propertyImpacts.impact(
        glossary.getFullyQualifiedName(), propertyName, glossary.getPropertyDefinitions());
  }

  /** The stored row carries no empty property container. */
  @Override
  protected ObjectNode storageJsonNode(Glossary entity) {
    ObjectNode node = super.storageJsonNode(entity);
    if (node.has(PROPERTY_FIELDS) && node.get(PROPERTY_FIELDS).isEmpty()) {
      node.remove(PROPERTY_FIELDS);
    }
    return node;
  }

  @Override
  protected Glossary prepareForVersionHistory(Glossary entity) {
    if (entity.getPropertyDefinitions() == null || !entity.getPropertyDefinitions().isEmpty()) {
      return entity;
    }
    Glossary copy = JsonUtils.deepCopy(entity, Glossary.class);
    copy.setPropertyDefinitions(null);
    return copy;
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("reviewers");
  }

  // The updater restores it when a PUT leaves it out; it cannot change after creation.
  @Override
  public Set<String> getFieldsKeptByPut() {
    Set<String> kept = new HashSet<>(super.getFieldsKeptByPut());
    kept.add("mutuallyExclusive");
    kept.add(PROPERTY_FIELDS);
    return Set.copyOf(kept);
  }

  @Override
  public void storeEntity(Glossary glossary, boolean update) {
    // Intake governs human creation, including PUT upserts; later edits to a glossary that predates
    // a required field must not be blocked by requirements intended for the creation form.
    if (!update) {
      validateIntakeForCreation(glossary);
    }
    store(glossary, update);
  }

  @Override
  public void storeEntities(List<Glossary> entities) {
    entities.forEach(this::validateIntakeForCreation);
    storeMany(entities);
  }

  private void validateIntakeForCreation(final Glossary glossary) {
    if (nullOrEmpty(glossary.getUpdatedBy())
        || !SubjectContext.getSubjectContext(glossary.getUpdatedBy()).isBot()) {
      IntakeFormValidator.validate(glossary, GLOSSARY);
    }
  }

  @Override
  public void storeRelationships(Glossary glossary) {
    // Nothing to do
  }

  private Integer getUsageCount(Glossary glossary) {
    return daoCollection
        .tagUsageDAO()
        .getTagCount(TagSource.GLOSSARY.ordinal(), glossary.getName());
  }

  private Integer getTermCount(Glossary glossary) {
    return daoCollection.glossaryTermDAO().listCount(termCountFilter(glossary));
  }

  // The count follows the navbar domain pick like the term list it labels, so they agree.
  private static ListFilter termCountFilter(Glossary glossary) {
    ListFilter filter =
        new ListFilter(Include.NON_DELETED)
            .addQueryParam("parent", FullyQualifiedName.build(glossary.getName()));
    EntityUtil.addNavbarDomainFilter(
        filter,
        Entity.GLOSSARY_TERM,
        () -> new ResourceContext<>(Entity.GLOSSARY, glossary.getId(), null));
    return filter;
  }

  @Override
  protected void postDelete(Glossary entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    // A soft delete cascades to the child terms without removing their labels from assets, so a
    // condition naming them still matches; rewriting it to false would switch off Deny rules that
    // still apply. A hard delete removes the labels, after which false is exactly what it matches.
    if (hardDelete) {
      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.removeByPrefixFromCondition(
                  condition, entity.getFullyQualifiedName(), PolicyConditionUpdater.TAG_FUNCTIONS));
    }
  }

  @Override
  public EntityRepository<Glossary>.EntityUpdater getUpdater(
      Glossary original, Glossary updated, Operation operation, ChangeSource changeSource) {
    return new GlossaryUpdater(original, updated, operation);
  }

  @Override
  public void entityRelationshipReindex(Glossary original, Glossary updated) {
    super.entityRelationshipReindex(original, updated);
    if (!Objects.equals(original.getFullyQualifiedName(), updated.getFullyQualifiedName())
        || !Objects.equals(original.getDisplayName(), updated.getDisplayName())) {
      updateAssetIndexes(original, updated);
    }
  }

  /** Export glossary as CSV */
  @Override
  public String exportToCsv(String name, String user, boolean recursive) throws IOException {
    return exportToCsv(name, user, recursive, null);
  }

  @Override
  public String exportToCsv(
      String name, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    Glossary glossary = getByName(null, name, Fields.EMPTY_FIELDS); // Validate glossary name
    GlossaryTermRepository repository =
        (GlossaryTermRepository) Entity.getEntityRepository(GLOSSARY_TERM);
    List<GlossaryTerm> terms =
        repository.listAllForCSV(
            repository.getFields(
                "owners,reviewers,tags,relatedTerms,synonyms,extension,parent,domains,propertyValues"),
            glossary.getFullyQualifiedName(),
            user);
    terms.sort(Comparator.comparing(EntityInterface<?>::getFullyQualifiedName));
    return new GlossaryCsv(glossary, user)
        .withPropertyCells(repository.propertyCellsForExport(terms, user))
        .exportCsv(terms, callback);
  }

  /** Load CSV provided for bulk upload */
  @Override
  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      CsvImportProgressCallback callback)
      throws IOException {
    Glossary glossary = getByName(null, name, Fields.EMPTY_FIELDS);
    GlossaryCsv glossaryCsv = new GlossaryCsv(glossary, user);
    return glossaryCsv.importCsv(csv, dryRun, callback);
  }

  public static class GlossaryCsv extends EntityCsv<GlossaryTerm> {
    public static final CsvDocumentation DOCUMENTATION =
        getCsvDocumentation(Entity.GLOSSARY, false);
    public static final List<CsvHeader> HEADERS = DOCUMENTATION.getHeaders();
    private static final String PROPERTIES_HEADER = "properties";
    private static final int PROPERTIES_COLUMN =
        HEADERS.stream().map(CsvHeader::getName).toList().indexOf(PROPERTIES_HEADER);
    private final Glossary glossary;
    private final Set<String> validRelationTypeNames;
    private Map<UUID, String> propertyCells = Map.of();
    // The terms this import moves or renames, by the fully qualified name they had before.
    private final Map<String, GlossaryTerm> movedTerms = new HashMap<>();
    // Ids by each path a term had when the file first moved one, or was given by a row since.
    // A row may name a parent by any of these.
    private final Map<String, UUID> termIdsByOldFqn = new HashMap<>();
    // The data products of the stored terms in the next rows, read together.
    private Map<UUID, List<EntityReference>> dataProducts = Map.of();
    private int rowsReadAhead = 0;
    // True while no row of this import can have anything to keep or check; computed on the first
    // row and dropped as soon as a row names a property.
    private Boolean withoutProperties;
    // Record numbers of the rows that reuse a term name, filled from the whole file on the first
    // row.
    private Set<Long> duplicateNameRows;

    GlossaryCsv(Glossary glossary, String user) {
      super(GLOSSARY_TERM, HEADERS, user);
      this.glossary = glossary;
      this.validRelationTypeNames = loadValidRelationTypeNames();
    }

    /** The {@code properties} cell of each term the export writes, by term id. */
    GlossaryCsv withPropertyCells(Map<UUID, String> cells) {
      this.propertyCells = cells;
      return this;
    }

    @Override
    protected int optionalTrailingColumns() {
      return 1;
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> csvRecords) throws IOException {
      GlossaryTermRepository repository =
          (GlossaryTermRepository) Entity.getEntityRepository(GLOSSARY_TERM);
      if (recordIndex >= rowsReadAhead) {
        readDataProductsAhead(repository, csvRecords);
      }
      CSVRecord csvRecord = getNextRecord(printer, csvRecords);
      if (csvRecord == null) return;
      if (duplicateNameRows == null) {
        duplicateNameRows =
            rowsReusingNames(
                csvRecords,
                HEADERS.size(),
                glossary.getFullyQualifiedName(),
                fqn -> repository.findByNameOrNull(fqn, Include.ALL) != null);
      }
      if (duplicateNameRows.contains(csvRecord.getRecordNumber())) {
        importFailure(
            printer,
            CatalogExceptionMessage.duplicateGlossaryTerm(
                csvRecord.get(1), glossary.getFullyQualifiedName()),
            csvRecord);
        return;
      }

      // TODO add header
      // Handle parent GlossaryTerm with dependency resolution
      EntityReference parentRef = null;
      String parentFqn = csvRecord.get(0);
      if (!nullOrEmpty(parentFqn)) {
        try {
          GlossaryTerm parentTerm = findParentTerm(parentFqn);
          parentFqn = parentTerm.getFullyQualifiedName();
          parentRef = parentTerm.getEntityReference();
        } catch (EntityNotFoundException ex) {
          // Fall back to regular lookup
          parentRef = getEntityReference(printer, csvRecord, 0, GLOSSARY_TERM);
        }
      }

      String glossaryTermFqn =
          termFqn(glossary.getFullyQualifiedName(), parentFqn, csvRecord.get(1));
      GlossaryTerm glossaryTerm =
          repository.startImportRow(
              new GlossaryTerm()
                  .withGlossary(glossary.getEntityReference())
                  .withName(csvRecord.get(1))
                  .withFullyQualifiedName(glossaryTermFqn),
              dataProducts);
      String storedFqn = glossaryTerm.getFullyQualifiedName();

      glossaryTerm
          .withParent(parentRef)
          .withName(csvRecord.get(1))
          .withFullyQualifiedName(glossaryTermFqn)
          .withDisplayName(csvRecord.get(2))
          .withDescription(csvRecord.get(3))
          .withSynonyms(CsvUtil.fieldToStrings(csvRecord.get(4)))
          .withRelatedTerms(getTermRelationsFromCsv(printer, csvRecord, 5))
          .withReferences(getTermReferences(printer, csvRecord))
          .withTags(
              getTagLabels(
                  printer, csvRecord, List.of(Pair.of(7, TagLabel.TagSource.CLASSIFICATION))))
          .withReviewers(getReviewers(printer, csvRecord, 8))
          .withOwners(getOwners(printer, csvRecord, 9))
          .withEntityStatus(getTermStatus(printer, csvRecord))
          .withStyle(getStyle(csvRecord))
          .withDomains(getDomainsForRules(printer, csvRecord, glossaryTerm))
          .withExtension(getExtension(printer, csvRecord, 14));

      // Validate to catch logical errors for both dry run and actual import
      if (processRecord) {
        try {
          repository.validateForDryRun(glossaryTerm, storedFqn, dryRunCreatedEntities);
          requireParentNotBelowTerm(parentFqn, storedFqn);
        } catch (Exception ex) {
          importFailure(printer, ex.getMessage(), csvRecord);
          processRecord = false;
          return;
        }
      }

      if (processRecord) {
        try {
          Map<String, List<String>> cell =
              GlossaryTermPropertyCsv.parse(csvRecord.get(PROPERTIES_COLUMN));
          if (!nullOrEmpty(cell)) {
            withoutProperties = false;
          }
          if (!isWithoutProperties(repository)) {
            repository.applyPropertiesForImport(
                glossaryTerm,
                cell,
                this::findPropertyReference,
                ChangeActor.recorded(importedBy, ImpersonationContext.getImpersonatedBy()));
          }
        } catch (RuntimeException ex) {
          importFailure(printer, ex.getMessage(), csvRecord);
          processRecord = false;
          return;
        }
      }

      if (processRecord) {
        createEntity(printer, csvRecord, glossaryTerm, GLOSSARY_TERM);
        if (isAccepted(glossaryTermFqn)) {
          recordMove(storedFqn, glossaryTerm);
        }
      }
    }

    private void readDataProductsAhead(
        GlossaryTermRepository repository, List<CSVRecord> csvRecords) {
      rowsReadAhead = Math.min(recordIndex + DEFAULT_BATCH_SIZE, csvRecords.size());
      List<String> fqns =
          csvRecords.subList(recordIndex, rowsReadAhead).stream()
              .filter(row -> row.size() == HEADERS.size() && !nullOrEmpty(row.get(1)))
              .map(
                  row ->
                      termFqn(
                          glossary.getFullyQualifiedName(),
                          storedParentFqn(row.get(0)),
                          row.get(1)))
              .toList();
      dataProducts = repository.getDataProductsByTerm(fqns);
    }

    private void recordMove(String storedFqn, GlossaryTerm term) {
      String fqn = term.getFullyQualifiedName();
      movedTerms.remove(fqn);
      if (!storedFqn.equals(fqn)) {
        if (termIdsByOldFqn.isEmpty()) {
          Entity.getEntityRepository(GLOSSARY_TERM)
              .getDao()
              .listDescendantIdFqnByPrefix(glossary.getFullyQualifiedName())
              .forEach(stored -> termIdsByOldFqn.put(stored.fqn, stored.id));
        }
        movedTerms.put(storedFqn, term);
        termIdsByOldFqn.put(fqn, term.getId());
      }
    }

    // A row that failed or is held for approval moves nothing.
    private boolean isAccepted(String fqn) {
      return Boolean.TRUE.equals(importResult.getDryRun())
          ? dryRunCreatedEntities.containsKey(fqn)
          : pendingEntityFQNs.contains(fqn);
    }

    // Rules check data products against the domains a term has or inherits. The import drops the
    // inherited ones again before it writes the term.
    private List<EntityReference> getDomainsForRules(
        CSVPrinter printer, CSVRecord csvRecord, GlossaryTerm term) {
      boolean mayInherit =
          processRecord && nullOrEmpty(csvRecord.get(13)) && !nullOrEmpty(term.getDataProducts());
      return getDomains(
          printer, csvRecord, 13, mayInherit ? inheritedDomains(term.getParent()) : null);
    }

    private List<EntityReference> inheritedDomains(EntityReference parentRef) {
      List<EntityReference> domains;
      if (parentRef == null) {
        Glossary stored =
            Entity.getEntity(glossary.getEntityReference(), FIELD_DOMAINS, Include.NON_DELETED);
        domains = stored.getDomains();
      } else {
        // A row of this file may not be stored yet, so it has not inherited either.
        String parentFqn = parentRef.getFullyQualifiedName();
        GlossaryTerm parent =
            movedTerms.getOrDefault(parentFqn, dryRunCreatedEntities.get(parentFqn));
        if (parent == null) {
          parent =
              getEntityWithDependencyResolution(
                  GLOSSARY_TERM, parentFqn, "parent,domains", Include.NON_DELETED);
        }
        // What the stored parent inherits may change with a row that moves one of its ancestors.
        List<EntityReference> ownDomains =
            listOrEmpty(parent.getDomains()).stream()
                .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
                .toList();
        domains = ownDomains.isEmpty() ? inheritedDomains(parent.getParent()) : ownDomains;
      }
      return listOrEmpty(domains).stream()
          .map(domain -> JsonUtils.deepCopy(domain, EntityReference.class).withInherited(true))
          .toList();
    }

    // Each of two rows can be possible alone and still put their terms under each other.
    private void requireParentNotBelowTerm(String parentFqn, String storedFqn) {
      if (!nullOrEmpty(parentFqn)) {
        String plannedParentFqn = plannedFqn(parentFqn);
        if (FullyQualifiedName.isParent(plannedParentFqn, plannedFqn(storedFqn))) {
          throw new IllegalArgumentException(
              CatalogExceptionMessage.invalidGlossaryTermMove(storedFqn, plannedParentFqn));
        }
      }
    }

    private GlossaryTerm findParentTerm(String parentFqn) {
      return findByAnyPath(
          GLOSSARY_TERM,
          parentFqn,
          fqn -> getEntityWithDependencyResolution(GLOSSARY_TERM, fqn, "", Include.NON_DELETED));
    }

    @Override
    protected EntityReference getEntityReferenceByName(String type, String fqn) {
      return findByAnyPath(type, fqn, path -> super.getEntityReferenceByName(type, path));
    }

    // A file that moves a term usually still names the old path in its other rows.
    private <R> R findByAnyPath(String type, String fqn, Function<String, R> find) {
      R found;
      try {
        found = find.apply(fqn);
      } catch (EntityNotFoundException ex) {
        String currentFqn = GLOSSARY_TERM.equals(type) ? currentFqn(fqn) : fqn;
        if (currentFqn.equals(fqn)) {
          throw ex;
        }
        found = find.apply(currentFqn);
      }
      return found;
    }

    // A preview stores nothing, so every term is still at the path it had before the file.
    private String storedParentFqn(String parentFqn) {
      boolean isUnmoved = nullOrEmpty(parentFqn) || Boolean.TRUE.equals(importResult.getDryRun());
      return isUnmoved ? parentFqn : currentFqn(parentFqn);
    }

    private String currentFqn(String fqn) {
      return follow(
          fqn, termIdsByOldFqn.keySet(), oldFqn -> storedFqn(termIdsByOldFqn.get(oldFqn)));
    }

    // The path a term has once the rows read so far are written.
    private String plannedFqn(String fqn) {
      return follow(
          fqn, movedTerms.keySet(), oldFqn -> movedTerms.get(oldFqn).getFullyQualifiedName());
    }

    // Replaces the closest known term on the path, then does so with the result again: the rest of
    // the path may name another moved term.
    private static String follow(String fqn, Set<String> known, UnaryOperator<String> newFqnOf) {
      Set<String> seen = new HashSet<>();
      String current = fqn;
      while (seen.add(current)) {
        String closest = current;
        while (closest != null && !known.contains(closest)) {
          closest = FullyQualifiedName.getParentFQN(closest);
        }
        if (closest != null) {
          current = newFqnOf.apply(closest) + current.substring(closest.length());
        }
      }
      return current;
    }

    private String storedFqn(UUID termId) {
      return Entity.getEntityReferenceById(GLOSSARY_TERM, termId, Include.ALL)
          .getFullyQualifiedName();
    }

    /**
     * The record numbers of the rows that would give a term a name, ignoring case, that the file
     * also gives a different term. Where one of those terms is stored, the rows of the others fail;
     * otherwise the rows of all but the first fail. Read from the whole file before any row is
     * imported, so a dry run and a real import reject the same rows whatever their order.
     */
    @VisibleForTesting
    public static Set<Long> rowsReusingNames(
        final List<CSVRecord> csvRecords,
        final int columnCount,
        final String glossaryFqn,
        final Predicate<String> isStored) {
      final Map<String, Map<String, List<Long>>> rowsByFqnByName = new HashMap<>();
      // The first record is the header; a row with the wrong column count is left to getNextRecord
      for (final CSVRecord csvRecord : csvRecords.subList(1, csvRecords.size())) {
        if (csvRecord.size() == columnCount && !nullOrEmpty(csvRecord.get(1))) {
          rowsByFqnByName
              .computeIfAbsent(
                  csvRecord.get(1).toLowerCase(Locale.ROOT), n -> new LinkedHashMap<>())
              .computeIfAbsent(
                  termFqn(glossaryFqn, csvRecord.get(0), csvRecord.get(1)),
                  fqn -> new ArrayList<>())
              .add(csvRecord.getRecordNumber());
        }
      }
      return rowsByFqnByName.values().stream()
          .filter(rowsByFqn -> rowsByFqn.size() > 1)
          .flatMap(rowsByFqn -> rowsOfOtherTerms(rowsByFqn, isStored).stream())
          .collect(Collectors.toSet());
    }

    /** The rows of the terms sharing one name other than the stored ones, or else the first. */
    private static List<Long> rowsOfOtherTerms(
        final Map<String, List<Long>> rowsByFqn, final Predicate<String> isStored) {
      final Set<String> stored =
          rowsByFqn.keySet().stream().filter(isStored).collect(Collectors.toSet());
      final Set<String> kept =
          stored.isEmpty() ? Set.of(rowsByFqn.keySet().iterator().next()) : stored;
      return rowsByFqn.entrySet().stream()
          .filter(entry -> !kept.contains(entry.getKey()))
          .flatMap(entry -> entry.getValue().stream())
          .toList();
    }

    private static String termFqn(
        final String glossaryFqn, final String parentFqn, final String name) {
      return nullOrEmpty(parentFqn)
          ? FullyQualifiedName.build(glossaryFqn, name)
          : FullyQualifiedName.add(parentFqn, name);
    }

    private boolean isWithoutProperties(GlossaryTermRepository repository) {
      if (withoutProperties == null) {
        withoutProperties = repository.glossaryHoldsNoProperties(glossary.getEntityReference());
      }
      return withoutProperties;
    }

    // A term this import creates earlier is looked up by name before it is stored. In a real run it
    // may still sit in the pending batch, and the write check of the reference needs it stored.
    private EntityReference findPropertyReference(String type, String fqn) {
      EntityInterface<?> created =
          GLOSSARY_TERM.equals(type) ? dryRunCreatedEntities.get(fqn) : null;
      if (created != null && pendingEntityFQNs.contains(fqn)) {
        flushPendingEntityOperations();
      }
      return created != null
          ? created.getEntityReference()
          : findByAnyPath(
              type, fqn, path -> Entity.getEntityReferenceByName(type, path, Include.ALL));
    }

    // Found by id: a moved term is not stored under the path its row gives it yet, and the batch
    // may have stored some of its rows before it failed.
    @Override
    protected EntityInterface<?> writeAlone(
        EntityRepository<EntityInterface<?>> repository, EntityInterface<?> entity) {
      GlossaryTermRepository terms =
          (GlossaryTermRepository) Entity.getEntityRepository(GLOSSARY_TERM);
      EntityInterface<?> written = entity;
      if (terms.isStored(entity.getId())) {
        terms.updateEachForImport(
            List.of((GlossaryTerm) entity), importedBy, ImpersonationContext.getImpersonatedBy());
      } else {
        written = super.writeAlone(repository, entity);
      }
      return written;
    }

    // As in a batch, a row that leaves the cell empty does not take away a relation that the row
    // of the other term names.
    @Override
    protected void afterWritingAlone(List<EntityInterface<?>> written) {
      GlossaryTermRepository terms =
          (GlossaryTermRepository) Entity.getEntityRepository(GLOSSARY_TERM);
      written.forEach(term -> terms.storeTermRelations((GlossaryTerm) term));
    }

    /**
     * A row that changes the values of a term that exists needs EditPropertyValues on it, on top
     * of what every row needs, so a deny of that operation holds in an import as it does in a patch.
     */
    @Override
    protected void authorizeRow(GlossaryTerm original, GlossaryTerm entity) {
      if (checksRowWrites() && original != null && changesValues(original, entity)) {
        authorize(
            new OperationContext(GLOSSARY_TERM, MetadataOperation.EDIT_PROPERTY_VALUES),
            new ResourceContext<>(GLOSSARY_TERM, original.getId(), null, Include.ALL));
      }
    }

    private static boolean changesValues(GlossaryTerm original, GlossaryTerm entity) {
      return !Objects.equals(
          nullOrEmpty(original.getPropertyValues()) ? null : original.getPropertyValues(),
          nullOrEmpty(entity.getPropertyValues()) ? null : entity.getPropertyValues());
    }

    private List<TermReference> getTermReferences(CSVPrinter printer, CSVRecord csvRecord)
        throws IOException {
      if (!processRecord) {
        return null;
      }
      String termRefs = csvRecord.get(6);
      if (nullOrEmpty(termRefs)) {
        return null;
      }
      List<String> termRefList = CsvUtil.fieldToStrings(termRefs);
      if (termRefList.size() % 2 != 0) {
        // List should have even numbered terms - termName and endPoint
        importFailure(
            printer,
            invalidField(
                6, "Term References should be given in the format referenceName;endpoint url."),
            csvRecord);
        processRecord = false;
        return null;
      }
      List<TermReference> list = new ArrayList<>();
      for (int i = 0; i < termRefList.size(); ) {
        list.add(
            new TermReference()
                .withName(termRefList.get(i++))
                .withEndpoint(URI.create(termRefList.get(i++))));
      }
      return list;
    }

    /**
     * Parse term relations from CSV field with support for relation type prefix.
     * Format: "relationType:termFQN" or just "termFQN" (defaults to "relatedTo").
     * Example: "synonym:Glossary.Term1;broader:Glossary.Term2;Glossary.Term3"
     */
    private List<TermRelation> getTermRelationsFromCsv(
        CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) throws IOException {
      if (!processRecord) {
        return null;
      }
      String fieldValue = csvRecord.get(fieldNumber);
      if (nullOrEmpty(fieldValue)) {
        return null;
      }

      List<TermRelation> termRelations = new ArrayList<>();
      String[] entries = fieldValue.split(FIELD_SEPARATOR);

      for (String entry : entries) {
        String relationType = "relatedTo"; // Default relation type
        String termFqn = entry.trim();

        // Check for relationType:fqn format
        int colonIndex = entry.indexOf(':');
        if (colonIndex > 0) {
          String prefix = entry.substring(0, colonIndex).trim();
          String suffix = entry.substring(colonIndex + 1).trim();

          if (isValidRelationType(prefix)) {
            relationType = prefix;
            termFqn = suffix;
          } else if (!prefix.contains(".")) {
            // Prefix has no dots, so it looks like an intended relation type, not part of an FQN
            importFailure(
                printer,
                invalidField(
                    fieldNumber,
                    String.format(
                        "Invalid relation type '%s' in entry '%s'. " + "Valid types: %s",
                        prefix, entry.trim(), getValidRelationTypeNames())),
                csvRecord);
            continue;
          }
          // If prefix contains dots, it's likely part of an FQN — treat entire string as FQN
        }

        // Resolve the term FQN to an EntityReference
        EntityReference termRef =
            getEntityReference(printer, csvRecord, fieldNumber, GLOSSARY_TERM, termFqn);
        if (termRef != null) {
          // By name, not id: an earlier row's term may not be in the DB yet (e.g. dry-run id)
          GlossaryTerm resolvedTerm =
              (GlossaryTerm) getEntityByName(GLOSSARY_TERM, termRef.getFullyQualifiedName());
          if (resolvedTerm.getEntityStatus() != null
              && resolvedTerm.getEntityStatus() != EntityStatus.APPROVED) {
            importFailure(
                printer,
                invalidField(
                    fieldNumber,
                    String.format(
                        "Glossary term '%s' must have APPROVED status. Current: %s",
                        termFqn, resolvedTerm.getEntityStatus())),
                csvRecord);
            processRecord = false;
            continue;
          }
          termRelations.add(new TermRelation().withTerm(termRef).withRelationType(relationType));
        }
      }

      return termRelations.isEmpty() ? null : termRelations;
    }

    private boolean isValidRelationType(String relationType) {
      return validRelationTypeNames.contains(relationType);
    }

    private String getValidRelationTypeNames() {
      return validRelationTypeNames.stream().sorted().collect(Collectors.joining(", "));
    }

    private static Set<String> loadValidRelationTypeNames() {
      RelationshipTypeResolver resolver =
          new RelationshipTypeResolver(Entity.getCollectionDAO().relationshipTypeDAO());
      return resolver.list().stream()
          .map(RelationshipType::getName)
          .collect(Collectors.toUnmodifiableSet());
    }

    private EntityStatus getTermStatus(CSVPrinter printer, CSVRecord csvRecord) throws IOException {
      if (!processRecord) {
        return null;
      }
      String termStatus = csvRecord.get(10);
      try {
        // A blank status leaves the stage to the lifecycle: an existing term keeps its stored
        // stage and a new one starts in the stage every new term starts in.
        return nullOrEmpty(termStatus) ? null : EntityFieldUtils.parseEntityStatus(termStatus);
      } catch (Exception ex) {
        // List should have even numbered terms - termName and endPoint
        importFailure(
            printer,
            invalidField(10, String.format("Glossary term status %s is invalid", termStatus)),
            csvRecord);
        processRecord = false;
        return null;
      }
    }

    private Style getStyle(CSVRecord csvRecord) {
      if (!processRecord) {
        return null;
      }
      String color = csvRecord.get(11);
      String iconURL = csvRecord.get(12);

      // If both fields are empty, explicitly return null to remove any existing style
      if (nullOrEmpty(color) && nullOrEmpty(iconURL)) {
        return null;
      }

      Style style = new Style();
      if (!nullOrEmpty(color)) {
        style.setColor(color);
      }
      if (!nullOrEmpty(iconURL)) {
        style.setIconURL(iconURL);
      }

      return style;
    }

    @Override
    protected void addRecord(CsvFile csvFile, GlossaryTerm entity) {
      List<String> recordList = new ArrayList<>();
      addEntityReference(recordList, entity.getParent());
      addField(recordList, entity.getName());
      addField(recordList, entity.getDisplayName());
      addField(recordList, entity.getDescription());
      CsvUtil.addFieldList(recordList, entity.getSynonyms());
      addTermRelations(recordList, entity.getRelatedTerms());
      addField(recordList, termReferencesToRecord(entity.getReferences()));
      addTagLabels(recordList, entity.getTags());
      addReviewers(recordList, entity.getReviewers());
      addOwners(recordList, entity.getOwners());
      addField(recordList, entity.getEntityStatus().value());
      addField(recordList, entity.getStyle() != null ? entity.getStyle().getColor() : null);
      addField(recordList, entity.getStyle() != null ? entity.getStyle().getIconURL() : null);
      addDomains(recordList, getDirectDomains(entity.getDomains()));
      addExtension(recordList, entity.getExtension());
      addField(recordList, propertyCells.get(entity.getId()));
      addRecord(csvFile, recordList);
    }

    private static List<EntityReference> getDirectDomains(List<EntityReference> domains) {
      return listOrEmpty(domains).stream()
          .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
          .toList();
    }

    private String termReferencesToRecord(List<TermReference> list) {
      return nullOrEmpty(list)
          ? null
          : list.stream()
              .map(
                  termReference ->
                      termReference.getName()
                          + CsvUtil.FIELD_SEPARATOR
                          + termReference.getEndpoint())
              .collect(Collectors.joining(FIELD_SEPARATOR));
    }

    private String reviewerReferencesToRecord(List<EntityReference> reviewers) {
      return nullOrEmpty(reviewers)
          ? null
          : reviewers.stream()
              .map(EntityReference::getName)
              .sorted()
              .collect(Collectors.joining(FIELD_SEPARATOR));
    }

    private String reviewerOwnerReferencesToRecord(List<EntityReference> owners) {
      return nullOrEmpty(owners)
          ? null
          : owners.stream()
              .map(EntityReference::getName)
              .collect(Collectors.joining(FIELD_SEPARATOR));
    }
  }

  private void updateAssetIndexes(Glossary original, Glossary updated) {
    String oldFqn = original.getFullyQualifiedName();
    String newFqn = updated.getFullyQualifiedName();

    // Re-index the glossary and all nested child terms from the renamed DB rows so each doc's own
    // FQN and the glossary/parent denorm reflect the new name. Drained on the request thread
    // post-commit = read-your-write, unlike the previous fire-and-forget reindexAcrossIndices that
    // raced the commit and left child terms stale. Rebuilding from the authoritative rows is
    // boundary-safe — getAllTerms matches on fixed-width fqnHash segments, where an ES
    // prefix-rewrite over the raw FQN would also hit sibling glossaries sharing a name prefix
    // (e.g. "Finance" vs "FinanceReports") and can't refresh glossary.name/fullyQualifiedName at
    // all. The child terms go out as one bulk request, not N individual ES round-trips.
    searchRepository.updateEntity(updated.getEntityReference());
    searchRepository.deferIfFlushScopeActive(
        () ->
            searchRepository.updateEntitiesByReference(
                getAllTerms(updated).stream().map(GlossaryTerm::getEntityReference).toList(),
                Include.ALL),
        "updateEntitiesByReference",
        updated.getId().toString(),
        newFqn,
        GLOSSARY_TERM);

    // Rewrite tags.tagFQN on every asset tagged with this glossary's terms in one synchronous
    // prefix update-by-query (refresh=true) — the same in-line mechanism GlossaryTerm rename uses.
    searchRepository.deferIfFlushScopeActive(
        () ->
            searchRepository
                .getSearchClient()
                .updateGlossaryTermByFqnPrefix(GLOBAL_SEARCH_ALIAS, oldFqn, newFqn, TAGS_FQN),
        "updateGlossaryTermByFqnPrefix",
        null,
        newFqn,
        GLOSSARY);
    searchRepository.refreshChunkAccessAfterRename(GLOSSARY, updated.getId(), oldFqn, newFqn);
  }

  private void updateEntityLinksOnGlossaryRename(String oldFqn, String newFqn, Glossary updated) {
    // update field relationships for feed
    daoCollection.fieldRelationshipDAO().renameByToFQN(oldFqn, newFqn);

    ConversationRepository conversations = Entity.getConversationRepository();
    conversations.updateEntityReference(updated.getEntityReference(), oldFqn);

    for (GlossaryTerm child : getAllTerms(updated)) {
      String childNewFqn = child.getFullyQualifiedName();
      if (!nullOrEmpty(childNewFqn) && childNewFqn.startsWith(newFqn)) {
        String childOldFqn = oldFqn + childNewFqn.substring(newFqn.length());
        conversations.updateEntityReference(child.getEntityReference(), childOldFqn);
      }
    }
  }

  @Override
  protected Set<String> getNestedFqnEntityTypes() {
    return Set.of(GLOSSARY_TERM);
  }

  private List<GlossaryTerm> getAllTerms(Glossary glossary) {
    // Get all the hierarchically nested terms of the glossary
    List<String> jsons =
        daoCollection.glossaryTermDAO().getNestedTerms(glossary.getFullyQualifiedName());
    return JsonUtils.readObjects(jsons, GlossaryTerm.class);
  }

  /** Handles entity updated from PUT and POST operation. */
  public class GlossaryUpdater extends EntityUpdater {
    private boolean renameProcessed = false;
    private boolean storedEditChecked = false;

    public GlossaryUpdater(Glossary original, Glossary updated, Operation operation) {
      super(original, updated, operation);
      renameAllowed = true;
    }

    @Override
    protected void resetForRetryAttempt() {
      renameProcessed = false;
      storedEditChecked = false;
    }

    @Override
    protected Runnable locksBeforeFlush() {
      final List<GlossaryTermProperty> definitionsWritten =
          operation.isPut()
              ? GlossaryTermPropertyPermissions.afterPut(
                  original.getPropertyDefinitions(),
                  updated.getPropertyDefinitions(),
                  updatedByBot())
              : updated.getPropertyDefinitions();
      final GlossaryPropertyScopeLock lock =
          GlossaryPropertyScopeLock.ofGlossaryWrite(original, definitionsWritten);
      return () -> lock.take(daoCollection.glossaryDAO());
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      // The checks and the purge look the terms up under the glossary's stored name, so they run
      // before a rename moves them.
      updatePropertyDefinitions(
          GlossaryTermPropertyPass.of(consolidatingChanges, storedEditChecked));
      compareAndUpdate("name", () -> updateName(updated));
      // Mutually exclusive cannot be updated
      updated.setMutuallyExclusive(original.getMutuallyExclusive());
    }

    private void updatePropertyDefinitions(GlossaryTermPropertyPass pass) {
      if (pass.checks()) {
        checkAndNormalizeDefinitions();
      }
      if (pass.records()) {
        recordListChange(
            PROPERTY_FIELDS,
            listOrEmpty(original.getPropertyDefinitions()),
            listOrEmpty(updated.getPropertyDefinitions()),
            new ArrayList<>(),
            new ArrayList<>(),
            Objects::equals);
      }
      if (pass.purges()) {
        ((GlossaryTermRepository) Entity.getEntityRepository(GLOSSARY_TERM))
            .removePropertyEntriesBelow(
                original.getFullyQualifiedName(),
                GlossaryPropertyGuard.namesLosingEntries(original, updated),
                new Writer(updated.getUpdatedBy(), updated.getUpdatedAt()));
        storedEditChecked = true;
      }
    }

    private void checkAndNormalizeDefinitions() {
      applyPutProtocolToDefinitions();
      if (!isDeleteOrRestoreOfStoredDefinitions()) {
        propertyGuard.checkEdit(original, updated);
      }
      if (nullOrEmpty(updated.getPropertyDefinitions())) {
        updated.setPropertyDefinitions(null);
      }
    }

    // A PUT that restores a glossary can also change its definitions, and that write is checked.
    private boolean isDeleteOrRestoreOfStoredDefinitions() {
      return (Boolean.TRUE.equals(original.getDeleted())
              || Boolean.TRUE.equals(updated.getDeleted()))
          && GlossaryTermPropertyChange.between(
                  original.getPropertyDefinitions(), updated.getPropertyDefinitions())
              .isEmpty();
    }

    // The protocol of extension and style: a PUT that omits the list keeps the stored one, a PUT
    // that sends one replaces it, and a bot PUT only adds to what is stored.
    private void applyPutProtocolToDefinitions() {
      if (operation.isPut()) {
        updated.setPropertyDefinitions(
            new ArrayList<>(
                GlossaryTermPropertyPermissions.afterPut(
                    original.getPropertyDefinitions(),
                    updated.getPropertyDefinitions(),
                    updatedByBot())));
      }
    }

    public void updateName(Glossary updated) {
      // Use getOriginalFqn() which was captured at EntityUpdater construction time.
      // This is reliable even after revert() reassigns 'original' to 'previous'.
      String oldFqn = getOriginalFqn();
      setFullyQualifiedName(updated);
      String newFqn = updated.getFullyQualifiedName();

      if (oldFqn.equals(newFqn)) {
        return;
      }

      // Only process the rename once per update operation.
      if (renameProcessed) {
        return;
      }
      renameProcessed = true;

      if (ProviderType.SYSTEM.equals(original.getProvider())) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.systemEntityRenameNotAllowed(original.getName(), entityType));
      }

      // Glossary name changed - update tag names starting from glossary and all the children tags
      LOG.info("Glossary FQN changed from {} to {}", oldFqn, newFqn);
      // Drop cache entries for every glossary term under this glossary BEFORE we rewrite the DB.
      // Capture the descendants so the post-write pass can re-evict any entry a racing reader
      // re-populated with the pre-rename row between this call and glossaryTermDAO.updateFqn.
      // The pass below runs after updateFqn but inside this transaction — see
      // EntityRepository.invalidateCacheForRenameCascade for the residual pre-commit window.
      List<EntityDAO.EntityIdFqnPair> renamedTerms =
          EntityRepository.invalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, oldFqn);
      daoCollection.glossaryTermDAO().updateFqn(oldFqn, newFqn);
      daoCollection.tagUsageDAO().updateTagPrefix(TagSource.GLOSSARY.ordinal(), oldFqn, newFqn);
      recordChange("name", FullyQualifiedName.unquoteName(oldFqn), updated.getName());
      invalidateGlossary(updated.getId());

      // update Tags Of Glossary On Rename
      daoCollection.tagUsageDAO().deleteTagsByTarget(oldFqn);
      List<TagLabel> updatedTags = updated.getTags();
      updatedTags.sort(compareTagLabel);
      applyTags(updatedTags, newFqn);
      daoCollection
          .tagUsageDAO()
          .renameByTargetFQNHash(TagSource.CLASSIFICATION.ordinal(), oldFqn, newFqn);
      updateEntityLinksOnGlossaryRename(oldFqn, newFqn, updated);

      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.renamePrefixInCondition(
                  condition, oldFqn, newFqn, PolicyConditionUpdater.TAG_FUNCTIONS));

      // Cascade rename into the search index — child term FQNs and the embedded glossary denorm
      // (glossary.name / glossary.fullyQualifiedName) must reflect the new name. This used to be
      // driven by entityRelationshipReindex, which has no caller since PR #19550, so the call has
      // to happen inline here (mirroring Domain / Classification / GlossaryTerm renames).
      updateAssetIndexes(original, updated);

      finishInvalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, renamedTerms);
    }

    public void invalidateGlossary(UUID classificationId) {
      // Glossary name changed. Invalidate the glossary and its children terms
      EntityRepository.CACHE_WITH_ID.invalidate(new ImmutablePair<>(GLOSSARY, classificationId));
      List<EntityRelationshipRecord> tags =
          findToRecords(classificationId, GLOSSARY, Relationship.CONTAINS, GLOSSARY_TERM);
      for (EntityRelationshipRecord tagRecord : tags) {
        invalidateTerms(tagRecord.getId());
      }
    }

    private void invalidateTerms(UUID termId) {
      // The name of the glossary changed or parent changed. Invalidate that tag and all the
      // children from the cache
      List<EntityRelationshipRecord> tagRecords =
          findToRecords(termId, GLOSSARY_TERM, Relationship.CONTAINS, GLOSSARY_TERM);
      EntityRepository.CACHE_WITH_ID.invalidate(new ImmutablePair<>(GLOSSARY_TERM, termId));
      for (EntityRelationshipRecord tagRecord : tagRecords) {
        invalidateTerms(tagRecord.getId());
      }
    }
  }
}
