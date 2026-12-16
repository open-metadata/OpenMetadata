/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.util;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.jdbi3.ListFilter.NULL_PARAM;
import static org.openmetadata.service.jdbi3.RoleRepository.DOMAIN_ONLY_ACCESS_ROLE;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.Getter;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.binary.Hex;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.*;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.AccessControlDAOs.UsageDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityVersionPair;
import org.openmetadata.service.jdbi3.DomainFilterExclusions;
import org.openmetadata.service.jdbi3.DomainNavFilter;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.ActiveDomainContext;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.DomainAccessFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

@Slf4j
public final class EntityUtil {
  private static final String ALL_ALIAS = "all";
  private static final int TABLE_FQN_PARTS = 4;
  //
  // Comparators used for sorting list based on the given type
  //
  public static final Comparator<EntityReference> compareEntityReference =
      Comparator.comparing(EntityReference::getName);
  public static final Comparator<EntityReference> compareEntityReferenceById =
      Comparator.comparing(EntityReference::getId).thenComparing(EntityReference::getType);
  public static final Comparator<EntityVersionPair> compareVersion =
      Comparator.comparing(EntityVersionPair::getVersion);
  public static final Comparator<TagLabel> compareTagLabel =
      Comparator.comparing(TagLabel::getTagFQN);
  public static final Comparator<FieldChange> compareFieldChange =
      Comparator.comparing(FieldChange::getName);
  public static final Comparator<TableConstraint> compareTableConstraint =
      Comparator.comparing(TableConstraint::getConstraintType);
  public static final Comparator<ChangeEvent> compareChangeEvent =
      Comparator.comparing(ChangeEvent::getTimestamp);
  public static final Comparator<GlossaryTerm> compareGlossaryTerm =
      Comparator.comparing(GlossaryTerm::getName);
  public static final Comparator<CustomProperty> compareCustomProperty =
      Comparator.comparing(CustomProperty::getName);

  //
  // Matchers used for matching two items in a list
  //
  public static final BiPredicate<Object, Object> objectMatch = Object::equals;

  public static final BiPredicate<EntityReference, EntityReference> entityReferenceMatch =
      (ref1, ref2) -> ref1.getId().equals(ref2.getId()) && ref1.getType().equals(ref2.getType());
  public static final BiPredicate<List<EntityReference>, List<EntityReference>>
      entityReferenceListMatch =
          (list1, list2) -> {
            if (list1 == null || list2 == null) {
              return list1 == list2;
            }
            if (list1.size() != list2.size()) {
              return false;
            }
            for (int i = 0; i < list1.size(); i++) {
              EntityReference ref1 = list1.get(i);
              EntityReference ref2 = list2.get(i);
              if (ref1 == null || ref2 == null || !entityReferenceMatch.test(ref1, ref2)) {
                return false;
              }
            }
            return true;
          };
  public static final BiPredicate<TagLabel, TagLabel> tagLabelMatch =
      (tag1, tag2) ->
          tag1.getTagFQN().equals(tag2.getTagFQN()) && tag1.getSource().equals(tag2.getSource());

  public static final BiPredicate<Task, Task> taskMatch =
      (task1, task2) -> task1.getName().equals(task2.getName());

  public static final BiPredicate<String, String> stringMatch = String::equals;

  public static final BiPredicate<Column, Column> columnMatch =
      (column1, column2) ->
          column1.getName().equalsIgnoreCase(column2.getName())
              && column1.getDataType() == column2.getDataType()
              && column1.getArrayDataType() == column2.getArrayDataType();

  public static final BiPredicate<Column, Column> columnNameMatch =
      (column1, column2) -> column1.getName().equalsIgnoreCase(column2.getName());

  public static final BiPredicate<TableConstraint, TableConstraint> tableConstraintMatch =
      (constraint1, constraint2) ->
          constraint1.getConstraintType() == constraint2.getConstraintType()
              && constraint1.getColumns().equals(constraint2.getColumns())
              && Objects.equals(constraint1.getReferredColumns(), constraint2.getReferredColumns());

  /**
   * Sort a constraint's column and referredColumn lists together as pairs keyed by the local
   * column name, so that the FK mapping {@code columns[i] → referredColumns[i]} is preserved
   * after normalization. When there is no column-for-column mapping ({@code referredColumns} is
   * null or its size differs from {@code columns}), each list is sorted on its own as before.
   */
  public static void sortConstraintPairs(TableConstraint constraint) {
    final List<String> columns = constraint.getColumns();
    final List<String> referredColumns = constraint.getReferredColumns();
    if (isPairedByPosition(columns, referredColumns)) {
      sortPairsByLocalColumn(columns, referredColumns);
    } else {
      sortIfPresent(columns);
      sortIfPresent(referredColumns);
    }
  }

  private static boolean isPairedByPosition(List<String> columns, List<String> referredColumns) {
    return columns != null && referredColumns != null && columns.size() == referredColumns.size();
  }

  private static void sortPairsByLocalColumn(List<String> columns, List<String> referredColumns) {
    final List<Integer> order =
        IntStream.range(0, columns.size())
            .boxed()
            .sorted(Comparator.comparing(columns::get))
            .toList();
    final List<String> sortedColumns = order.stream().map(columns::get).toList();
    final List<String> sortedReferredColumns = order.stream().map(referredColumns::get).toList();
    columns.clear();
    columns.addAll(sortedColumns);
    referredColumns.clear();
    referredColumns.addAll(sortedReferredColumns);
  }

  private static void sortIfPresent(List<String> values) {
    if (values != null) {
      Collections.sort(values);
    }
  }

  public static final BiPredicate<MlFeature, MlFeature> mlFeatureMatch = MlFeature::equals;
  public static final BiPredicate<MlHyperParameter, MlHyperParameter> mlHyperParameterMatch =
      MlHyperParameter::equals;

  public static final BiPredicate<GlossaryTerm, GlossaryTerm> glossaryTermMatch =
      (filter1, filter2) -> filter1.getFullyQualifiedName().equals(filter2.getFullyQualifiedName());

  public static final BiPredicate<ContainerFileFormat, ContainerFileFormat>
      containerFileFormatMatch = Enum::equals;
  public static final BiPredicate<TermReference, TermReference> termReferenceMatch =
      (ref1, ref2) ->
          ref1.getName().equals(ref2.getName()) && ref1.getEndpoint().equals(ref2.getEndpoint());

  public static final BiPredicate<CustomProperty, CustomProperty> customFieldMatch =
      (ref1, ref2) ->
          ref1.getName().equals(ref2.getName())
              && entityReferenceMatch.test(ref1.getPropertyType(), ref2.getPropertyType());

  public static final BiPredicate<Rule, Rule> ruleMatch =
      (ref1, ref2) -> ref1.getName().equals(ref2.getName());

  public static final BiPredicate<Field, Field> schemaFieldMatch =
      (field1, field2) ->
          field1.getName().equalsIgnoreCase(field2.getName())
              && field1.getDataType() == field2.getDataType();

  public static final BiPredicate<SearchIndexField, SearchIndexField> searchIndexFieldMatch =
      (field1, field2) ->
          field1.getName().equalsIgnoreCase(field2.getName())
              && field1.getDataType() == field2.getDataType();

  private EntityUtil() {}

  /** Validate that JSON payload can be turned into POJO object */
  public static <T> T validate(Object id, String json, Class<T> clz)
      throws WebApplicationException {
    T entity = null;
    if (json != null) {
      entity = JsonUtils.readValue(json, clz);
    }
    if (entity == null) {
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(clz.getSimpleName(), id.toString()));
    }
    return entity;
  }

  public static List<EntityReference> populateEntityReferences(List<EntityReference> list) {
    if (nullOrEmpty(list)) {
      return list;
    }

    long startTime = System.currentTimeMillis();

    // Create a mutable copy to avoid UnsupportedOperationException on immutable lists
    List<EntityReference> mutableList = new ArrayList<>(list);

    // Group references by type and whether they have ID or need name-based lookup
    Map<String, List<EntityReference>> byIdByType =
        mutableList.stream()
            .filter(ref -> ref.getId() != null)
            .collect(Collectors.groupingBy(EntityReference::getType));

    Map<String, List<EntityReference>> byNameByType =
        mutableList.stream()
            .filter(ref -> ref.getId() == null && ref.getFullyQualifiedName() != null)
            .collect(Collectors.groupingBy(EntityReference::getType));

    // Track which references were successfully populated (not orphaned)
    Set<EntityReference> populatedRefs = new HashSet<>();
    int queryCount = 0;

    // Batch fetch by ID (most common case) - one query per entity type
    for (Map.Entry<String, List<EntityReference>> entry : byIdByType.entrySet()) {
      String entityType = entry.getKey();
      List<UUID> ids =
          entry.getValue().stream().map(EntityReference::getId).collect(Collectors.toList());
      queryCount++;

      try {
        List<EntityReference> fetched = Entity.getEntityReferencesByIds(entityType, ids, ALL);
        Map<UUID, EntityReference> fetchedMap =
            fetched.stream()
                .collect(Collectors.toMap(EntityReference::getId, ref -> ref, (a, b) -> a));

        for (EntityReference ref : entry.getValue()) {
          EntityReference fetched2 = fetchedMap.get(ref.getId());
          if (fetched2 != null) {
            copy(fetched2, ref);
            populatedRefs.add(ref);
          } else {
            LOG.info("Skipping orphaned entity reference: {} {}", ref.getType(), ref.getId());
          }
        }
      } catch (Exception e) {
        // Fallback to individual fetch on batch failure
        LOG.warn(
            "Batch fetch failed for type {}, falling back to individual fetch: {}",
            entityType,
            e.getMessage());
        for (EntityReference ref : entry.getValue()) {
          try {
            EntityReference ref2 = Entity.getEntityReference(ref, ALL);
            copy(ref2, ref);
            populatedRefs.add(ref);
          } catch (EntityNotFoundException ex) {
            LOG.info(
                "Skipping orphaned entity reference: {} {} - {}",
                ref.getType(),
                ref.getId(),
                ex.getMessage());
          }
        }
      }
    }

    // Fetch by name (less common path - still individual queries)
    for (Map.Entry<String, List<EntityReference>> entry : byNameByType.entrySet()) {
      for (EntityReference ref : entry.getValue()) {
        queryCount++;
        try {
          EntityReference ref2 =
              Entity.getEntityReferenceByName(ref.getType(), ref.getFullyQualifiedName(), ALL);
          copy(ref2, ref);
          populatedRefs.add(ref);
        } catch (EntityNotFoundException e) {
          LOG.info(
              "Skipping orphaned entity reference: {} {} - {}",
              ref.getType(),
              ref.getFullyQualifiedName(),
              e.getMessage());
        }
      }
    }

    // Remove orphaned references (those that weren't successfully populated)
    mutableList.removeIf(ref -> !populatedRefs.contains(ref));

    mutableList.sort(compareEntityReference);

    LOG.debug(
        "populateEntityReferences: {} refs -> {} queries in {}ms",
        mutableList.size(),
        queryCount,
        System.currentTimeMillis() - startTime);

    return mutableList;
  }

  public static List<EntityReference> validateAndPopulateEntityReferences(
      List<EntityReference> list) {
    if (list != null) {
      for (EntityReference ref : list) {
        EntityReference ref2 = Entity.getEntityReference(ref, ALL);
        EntityUtil.copy(ref2, ref);
      }
      list.sort(compareEntityReference);
    }
    return list;
  }

  public static List<EntityReference> getEntityReferences(List<EntityRelationshipRecord> list) {
    if (nullOrEmpty(list)) {
      return Collections.emptyList();
    }

    long startTime = System.currentTimeMillis();

    // Group by entity type for batch fetch - reduces N queries to M queries (where M = unique
    // types)
    Map<String, List<UUID>> idsByType =
        list.stream()
            .collect(
                Collectors.groupingBy(
                    EntityRelationshipRecord::getType,
                    Collectors.mapping(EntityRelationshipRecord::getId, Collectors.toList())));

    List<EntityReference> refs = new ArrayList<>();
    int queryCount = 0;

    for (Map.Entry<String, List<UUID>> entry : idsByType.entrySet()) {
      String entityType = entry.getKey();
      List<UUID> ids = entry.getValue();
      queryCount++;

      try {
        List<EntityReference> typeRefs = Entity.getEntityReferencesByIds(entityType, ids, ALL);
        refs.addAll(typeRefs);
      } catch (Exception e) {
        // Fallback for partial failures - fetch individually to handle deleted entities gracefully
        LOG.warn(
            "Batch fetch failed for type {}, falling back to individual fetch: {}",
            entityType,
            e.getMessage());
        for (UUID id : ids) {
          try {
            refs.add(Entity.getEntityReferenceById(entityType, id, ALL));
          } catch (EntityNotFoundException ex) {
            LOG.info(
                "Skipping deleted entity reference: {} {} - {}", entityType, id, ex.getMessage());
          }
        }
      }
    }

    refs.sort(compareEntityReference);

    LOG.debug(
        "getEntityReferences: {} records -> {} types -> {} queries in {}ms",
        list.size(),
        idsByType.size(),
        queryCount,
        System.currentTimeMillis() - startTime);

    return refs;
  }

  public static List<EntityReference> populateEntityReferencesById(
      List<UUID> list, String entityType) {
    List<EntityReference> refs = toEntityReferences(list, entityType);
    return populateEntityReferences(refs);
  }

  public static EntityReference validateEntityLink(EntityLink entityLink) {
    rejectColumnInTableFqn(entityLink, ALL);
    String entityType = entityLink.getEntityType();
    String fqn = entityLink.getEntityFQN();
    return Entity.getEntityReferenceByName(entityType, fqn, ALL);
  }

  /**
   * A table FQN always has exactly four parts (service.database.schema.table), so a table link with
   * more parts may be a column written in dot notation. When the first four parts name an existing
   * table, reject the link with the column link to use instead of reporting the whole string as a
   * missing table. A dotted name left unquoted, whose first four parts are not a table, falls
   * through to the normal lookup and its not-found error.
   *
   * <p>Only the table is checked, not the column: this runs before callers authorize the link, so
   * answering differently for an existing column would tell a caller who cannot view the table
   * which column names it has. {@code include} is the one the caller resolves the link with, so
   * the hint never names a table that caller would then report as missing.
   */
  public static void rejectColumnInTableFqn(EntityLink entityLink, Include include) {
    String[] parts =
        Entity.TABLE.equals(entityLink.getEntityType())
            ? FullyQualifiedName.split(entityLink.getEntityFQN())
            : new String[0];
    if (parts.length > TABLE_FQN_PARTS) {
      String tableFqn = FullyQualifiedName.build(Arrays.copyOfRange(parts, 0, TABLE_FQN_PARTS));
      String columnName =
          FullyQualifiedName.build(Arrays.copyOfRange(parts, TABLE_FQN_PARTS, parts.length));
      if (Entity.findByNameOrNull(Entity.TABLE, tableFqn, include) != null) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.columnInTableEntityLink(
                entityLink.getLinkString(), tableFqn, columnName));
      }
    }
  }

  public static String buildEntityLink(String entityType, String fullyQualifiedName) {
    return String.format("<#E::%s::%s>", entityType, fullyQualifiedName);
  }

  public static UsageDetails getLatestUsage(UsageDAO usageDAO, UUID entityId) {
    LOG.debug("Getting latest usage for {}", entityId);
    UsageDetails details = usageDAO.getLatestUsage(entityId.toString());
    if (details == null) {
      LOG.debug("Usage details not found. Sending default usage");
      UsageStats stats = new UsageStats().withCount(0).withPercentileRank(0.0);
      details =
          new UsageDetails()
              .withDailyStats(stats)
              .withWeeklyStats(stats)
              .withMonthlyStats(stats)
              .withDate(RestUtil.DATE_FORMAT.format(LocalDate.now()));
    }
    return details;
  }

  public static Map<UUID, UsageDetails> getLatestUsageForEntities(
      UsageDAO usageDAO, List<UUID> entityIds) {
    Map<UUID, UsageDetails> usageMap = new HashMap<>();
    if (entityIds == null || entityIds.isEmpty()) {
      return usageMap;
    }

    // Convert UUIDs to strings for the batch query
    List<String> entityIdStrings = entityIds.stream().map(UUID::toString).toList();

    // Use the new batch query method for efficient bulk fetching
    List<UsageDAO.UsageDetailsWithId> usageDetailsList =
        usageDAO.getLatestUsageBatch(entityIdStrings);

    // Convert the list back to a map keyed by UUID
    for (UsageDAO.UsageDetailsWithId usageWithId : usageDetailsList) {
      if (usageWithId != null && usageWithId.getEntityId() != null) {
        usageMap.put(UUID.fromString(usageWithId.getEntityId()), usageWithId.getUsageDetails());
      }
    }

    // For entities without usage data, provide default usage details
    for (UUID entityId : entityIds) {
      if (!usageMap.containsKey(entityId)) {
        UsageStats defaultStats = new UsageStats().withCount(0).withPercentileRank(0.0);
        UsageDetails defaultUsage =
            new UsageDetails()
                .withDailyStats(defaultStats)
                .withWeeklyStats(defaultStats)
                .withMonthlyStats(defaultStats)
                .withDate(RestUtil.DATE_FORMAT.format(LocalDate.now()));
        usageMap.put(entityId, defaultUsage);
      }
    }

    return usageMap;
  }

  /** Merge two sets of tags */
  /** Merges the tags of {@code columns} and of every column nested under them. */
  public static void mergeColumnTags(List<TagLabel> mergeTo, List<Column> columns) {
    for (Column column : listOrEmpty(columns)) {
      mergeTags(mergeTo, column.getTags());
      mergeColumnTags(mergeTo, column.getChildren());
    }
  }

  /** Merges the tags of schema {@code fields} and of every field nested under them. */
  public static void mergeFieldTags(List<TagLabel> mergeTo, List<Field> fields) {
    for (Field field : listOrEmpty(fields)) {
      mergeTags(mergeTo, field.getTags());
      mergeFieldTags(mergeTo, field.getChildren());
    }
  }

  public static void mergeTags(List<TagLabel> mergeTo, List<TagLabel> mergeFrom) {
    if (nullOrEmpty(mergeFrom)) {
      return;
    }
    for (TagLabel fromTag : mergeFrom) {
      TagLabel tag =
          mergeTo.stream().filter(t -> tagLabelMatch.test(t, fromTag)).findAny().orElse(null);
      if (tag == null) { // The tag does not exist in the mergeTo list. Add it.
        mergeTo.add(fromTag);
      }
    }
  }

  public static List<String> getJsonDataResources(String path) throws IOException {
    return CommonUtil.getResources(Pattern.compile(path));
  }

  public static <T extends EntityInterface<?>> List<String> toFQNs(List<T> entities) {
    if (entities == null) {
      return Collections.emptyList();
    }
    List<String> entityReferences = new ArrayList<>();
    for (T entity : entities) {
      entityReferences.add(entity.getFullyQualifiedName());
    }
    return entityReferences;
  }

  public static List<UUID> strToIds(List<String> list) {
    return list.stream().map(UUID::fromString).collect(Collectors.toList());
  }

  public static List<EntityReference> toEntityReferences(List<UUID> ids, String entityType) {
    if (ids == null) {
      return null;
    }
    return ids.stream()
        .map(id -> new EntityReference().withId(id).withType(entityType))
        .collect(Collectors.toList());
  }

  public static List<EntityReference> validateToEntityReferences(
      List<UUID> ids, String entityType) {
    if (ids == null) {
      return null;
    }
    List<EntityReference> refs = new ArrayList<>();
    for (UUID id : ids) {
      refs.add(Entity.getEntityReferenceById(entityType, id, ALL));
    }
    return refs;
  }

  public static List<UUID> refToIds(List<EntityReference> refs) {
    if (refs == null) {
      return null;
    }
    return refs.stream().map(EntityReference::getId).collect(Collectors.toList());
  }

  public static <T> boolean isDescriptionRequired(Class<T> clz) {
    // Returns true if description field in entity is required
    try {
      java.lang.reflect.Field description = clz.getDeclaredField(Entity.FIELD_DESCRIPTION);
      return description.getAnnotation(NotNull.class) != null;
    } catch (NoSuchFieldException e) {
      return false;
    }
  }

  public static class Fields implements Iterable<String> {
    public static final Fields EMPTY_FIELDS = new Fields(Collections.emptySet());
    @Getter private final Set<String> fieldList;

    public Fields(Set<String> fieldList) {
      this.fieldList = fieldList;
    }

    public Fields(Set<String> allowedFields, String fieldsParam) {
      if (nullOrEmpty(fieldsParam)) {
        fieldList = new HashSet<>();
        return;
      }
      fieldList = new HashSet<>(Arrays.asList(fieldsParam.replace(" ", "").split(",")));
      for (String field : fieldList) {
        if (!allowedFields.contains(field)) {
          throw new IllegalArgumentException(CatalogExceptionMessage.invalidField(field));
        }
      }
    }

    public Fields(Set<String> allowedFields, String fieldsParam, boolean ignoreExtra) {
      if (nullOrEmpty(fieldsParam)) {
        this.fieldList = new HashSet<>();
        return;
      }

      Set<String> parsedFields = parseFields(fieldsParam);
      this.fieldList = validateFields(parsedFields, allowedFields, ignoreExtra);
    }

    private Set<String> validateFields(
        Set<String> inputFields, Set<String> allowedFields, boolean ignoreExtra) {

      Set<String> result = new HashSet<>();

      for (String field : inputFields) {
        if (allowedFields.contains(field)) {
          result.add(field);
        } else if (!ignoreExtra) {
          throw new IllegalArgumentException(CatalogExceptionMessage.invalidField(field));
        }
      }

      return result;
    }

    private Set<String> parseFields(String fieldsParam) {
      return Arrays.stream(fieldsParam.split(","))
          .map(String::trim)
          .filter(s -> !s.isEmpty())
          .collect(Collectors.toSet());
    }

    public Fields(Set<String> allowedFields, Set<String> fieldsParam) {
      if (nullOrEmpty(fieldsParam)) {
        fieldList = new HashSet<>();
        return;
      }
      for (String field : fieldsParam) {
        if (!allowedFields.contains(field)) {
          throw new IllegalArgumentException(CatalogExceptionMessage.invalidField(field));
        }
      }
      fieldList = new HashSet<>(fieldsParam);
    }

    public void addField(Set<String> allowedFields, String field) {
      if (!allowedFields.contains(field)) {
        throw new IllegalArgumentException(CatalogExceptionMessage.invalidField(field));
      }
      fieldList.add(field);
    }

    // Create Fields Objects by excluding certain fields
    public static Fields createWithExcludedFields(
        Set<String> allowedFields, Set<String> excludeFields) {
      Set<String> resultFields = new HashSet<>(allowedFields);
      if (excludeFields != null) {
        resultFields.removeAll(excludeFields);
      }
      return new Fields(allowedFields, resultFields);
    }

    public static Fields createWithExcludedFields(
        Set<String> allowedFields, String excludeFieldsParam) {
      Set<String> excludeFields = new HashSet<>();
      if (!nullOrEmpty(excludeFieldsParam)) {
        excludeFields =
            new HashSet<>(Arrays.asList(excludeFieldsParam.replace(" ", "").split(",")));
      }
      return createWithExcludedFields(allowedFields, excludeFields);
    }

    @Override
    public String toString() {
      return String.join(",", fieldList);
    }

    public boolean contains(String field) {
      return fieldList.contains(field);
    }

    @Override
    public @org.jetbrains.annotations.NotNull Iterator<String> iterator() {
      return fieldList.iterator();
    }
  }

  /**
   * Holds include values for relation fields, allowing per-field control over whether to include
   * deleted, non-deleted, or all related entities.
   *
   * <p>Usage: API parameter format is "field:include_value,field2:include_value2" Example:
   * "owners:non_deleted,followers:all,experts:deleted"
   */
  @Getter
  public static class RelationIncludes {
    private final Include defaultInclude;
    private final Map<String, Include> fieldIncludes;

    public RelationIncludes(Include defaultInclude) {
      this.defaultInclude = defaultInclude != null ? defaultInclude : ALL;
      this.fieldIncludes = new HashMap<>();
    }

    public RelationIncludes(Include defaultInclude, String includeRelationsParam) {
      this.defaultInclude = defaultInclude != null ? defaultInclude : ALL;
      this.fieldIncludes = parseIncludeRelations(includeRelationsParam);
    }

    public RelationIncludes(Include defaultInclude, Map<String, Include> fieldIncludes) {
      this.defaultInclude = defaultInclude != null ? defaultInclude : ALL;
      this.fieldIncludes = fieldIncludes != null ? new HashMap<>(fieldIncludes) : new HashMap<>();
    }

    public Include getIncludeFor(String fieldName) {
      return fieldIncludes.getOrDefault(fieldName, defaultInclude);
    }

    public boolean hasFieldSpecificInclude(String fieldName) {
      return fieldIncludes.containsKey(fieldName);
    }

    private static Map<String, Include> parseIncludeRelations(String includeRelationsParam) {
      Map<String, Include> result = new HashMap<>();
      if (nullOrEmpty(includeRelationsParam)) {
        return result;
      }
      String[] pairs = includeRelationsParam.split(",");
      for (String pair : pairs) {
        String[] parts = pair.trim().split(":");
        if (parts.length == 2) {
          String fieldName = parts[0].trim();
          String includeValue = parts[1].trim().toUpperCase().replace("-", "_");
          try {
            Include include = Include.valueOf(includeValue);
            result.put(fieldName, include);
          } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                "Invalid include value '"
                    + parts[1].trim()
                    + "' for field '"
                    + fieldName
                    + "'. Valid values are: all, deleted, non-deleted");
          }
        }
      }
      return result;
    }

    public static RelationIncludes fromInclude(Include include) {
      return new RelationIncludes(include);
    }
  }

  /**
   * Entity version extension name formed by entityType.version.versionNumber. Example -
   * `table.version.0.1`
   */
  public static String getVersionExtension(String entityType, Double version) {
    return String.format("%s.%s", getVersionExtensionPrefix(entityType), version.toString());
  }

  /**
   * Entity version extension name prefix formed by `entityType.version`. Example - `table.version`
   */
  public static String getVersionExtensionPrefix(String entityType) {
    return String.format("%s.%s", entityType, "version");
  }

  public static Double getVersion(String extension) {
    String[] s = extension.split("\\.");
    String versionString = s[2] + "." + s[3];
    return Double.valueOf(versionString);
  }

  public static String getLocalColumnName(String tableFqn, String columnFqn) {
    // Return for fqn=service:database:table:c1 -> c1
    // Return for fqn=service:database:table:c1:c2 -> c1:c2 (note different from just the local name
    // of the column c2)
    return columnFqn.replace(tableFqn + Entity.SEPARATOR, "");
  }

  public static String getFieldName(String... strings) {
    return String.join(Entity.SEPARATOR, strings);
  }

  /** Return rule field name of format "rules".ruleName.ruleFieldName */
  public static String getRuleField(Rule rule, String ruleField) {
    return ruleField == null
        ? FullyQualifiedName.build("rules", rule.getName())
        : FullyQualifiedName.build("rules", rule.getName(), ruleField);
  }

  /** Return customer property field name of format "customProperties".propertyName */
  public static String getCustomField(CustomProperty property, String propertyFieldName) {
    return propertyFieldName == null
        ? FullyQualifiedName.build("customProperties", property.getName())
        : FullyQualifiedName.build("customProperties", property.getName(), propertyFieldName);
  }

  /** Return extension field name of format "extension".fieldName */
  public static String getExtensionField(String key) {
    return FullyQualifiedName.build("extension", key);
  }

  public static Double previousVersion(Double version) {
    return Math.round((version - 0.1) * 10.0) / 10.0;
  }

  /**
   * Sets who wrote {@code entity} and the bot of the current request, null for a direct or a system
   * write. A write that rebuilds an entity from its stored copy must set both: the copy names the
   * bot of the previous change. See ADR:2026-11-16-every-version-names-the-bot-of-the-request-that-wrote-it.
   */
  public static void recordWriter(EntityInterface<?> entity, String updatedBy) {
    entity.setUpdatedBy(updatedBy);
    entity.setImpersonatedBy(ImpersonationContext.getImpersonatedBy());
  }

  public static Double nextVersion(Double version) {
    return Math.round((version + 0.1) * 10.0) / 10.0;
  }

  public static Double nextMajorVersion(Double version) {
    return Math.round((version + 1.0) * 10.0) / 10.0;
  }

  public static void copy(EntityReference from, EntityReference to) {
    to.withType(from.getType())
        .withId(from.getId())
        .withName(from.getName())
        .withDisplayName(from.getDisplayName())
        .withFullyQualifiedName(from.getFullyQualifiedName())
        .withDeleted(from.getDeleted());
  }

  public static List<TagLabel> toTagLabels(GlossaryTerm... terms) {
    List<TagLabel> list = new ArrayList<>();
    for (GlossaryTerm term : terms) {
      list.add(toTagLabel(term));
    }
    return list;
  }

  public static List<TagLabel> toTagLabels(Tag... tags) {
    List<TagLabel> list = new ArrayList<>();
    for (Tag tag : tags) {
      list.add(toTagLabel(tag));
    }
    return list;
  }

  public static TagLabel toTagLabel(GlossaryTerm term) {
    return new TagLabel()
        .withName(term.getName())
        .withDisplayName(term.getDisplayName())
        .withDescription(term.getDescription())
        .withStyle(term.getStyle())
        .withTagFQN(term.getFullyQualifiedName())
        .withDescription(term.getDescription())
        .withSource(TagSource.GLOSSARY);
  }

  public static TagLabel toTagLabel(Tag tag) {
    return new TagLabel()
        .withName(tag.getName())
        .withDisplayName(tag.getDisplayName())
        .withDescription(tag.getDescription())
        .withStyle(tag.getStyle())
        .withTagFQN(tag.getFullyQualifiedName())
        .withDescription(tag.getDescription())
        .withSource(TagSource.CLASSIFICATION);
  }

  public static String addField(String fields, String newField) {
    fields = fields == null ? "" : fields;
    return fields.isEmpty() ? newField : fields + ", " + newField;
  }

  public static void fieldAdded(ChangeDescription change, String fieldName, Object newValue) {
    if (change != null) {
      change.getFieldsAdded().add(new FieldChange().withName(fieldName).withNewValue(newValue));
    }
  }

  public static void fieldDeleted(ChangeDescription change, String fieldName, Object oldValue) {
    if (change != null) {
      change.getFieldsDeleted().add(new FieldChange().withName(fieldName).withOldValue(oldValue));
    }
  }

  public static void fieldUpdated(
      ChangeDescription change, String fieldName, Object oldValue, Object newValue) {
    if (change != null) {
      FieldChange fieldChange =
          new FieldChange().withName(fieldName).withOldValue(oldValue).withNewValue(newValue);
      change.getFieldsUpdated().add(fieldChange);
    }
  }

  public static MetadataOperation createOrUpdateOperation(ResourceContext<?> resourceContext) {
    return resourceContext.getEntity() == null
        ? MetadataOperation.CREATE
        : MetadataOperation.EDIT_ALL;
  }

  public static UUID getId(EntityReference ref) {
    return ref == null ? null : ref.getId();
  }

  public static String getFqn(EntityReference ref) {
    return ref == null ? null : ref.getFullyQualifiedName();
  }

  public static String getFqn(EntityInterface<?> entity) {
    return entity == null ? null : entity.getFullyQualifiedName();
  }

  public static List<String> getFqns(List<EntityReference> refs) {
    if (nullOrEmpty(refs)) {
      return null;
    }
    List<String> fqns = new ArrayList<>();
    for (EntityReference ref : refs) {
      fqns.add(getFqn(ref));
    }
    return fqns;
  }

  public static EntityReference getEntityReference(EntityInterface<?> entity) {
    return entity == null ? null : entity.getEntityReference();
  }

  public static EntityReference getEntityReference(String entityType, String fqn) {
    return fqn == null
        ? null
        : new EntityReference().withType(entityType).withFullyQualifiedName(fqn);
  }

  public static EntityReference getEntityReferenceByName(String entityType, String fqn) {
    return fqn == null ? null : Entity.getEntityReferenceByName(entityType, fqn, ALL);
  }

  public static List<EntityReference> getEntityReferences(String entityType, List<String> fqns) {
    if (nullOrEmpty(fqns)) {
      return null;
    }
    List<EntityReference> references = new ArrayList<>();
    for (String fqn : fqns) {
      references.add(Entity.getEntityReferenceByName(entityType, fqn, NON_DELETED));
    }
    return references;
  }

  // Get EntityReference by ID, used in extension(for Page)
  @SuppressWarnings("unused")
  public static List<EntityReference> getEntityReferencesById(String entityType, List<UUID> ids) {
    if (nullOrEmpty(ids)) {
      return null;
    }
    List<EntityReference> references = new ArrayList<>();
    for (UUID id : ids) {
      references.add(Entity.getEntityReferenceById(entityType, id, NON_DELETED));
    }
    return references;
  }

  public static Column getColumn(Table table, String columnName) {
    return table.getColumns().stream()
        .filter(c -> c.getName().equals(columnName))
        .findFirst()
        .orElse(null);
  }

  public static void sortByFQN(List<? extends EntityInterface<?>> entities) {
    // Sort entities by fullyQualifiedName
    entities.sort(Comparator.comparing(EntityInterface<?>::getFullyQualifiedName));
  }

  /**
   * This method is used to populate the entity with all details of EntityReference Users/Tools can
   * send minimum details required to set relationship as id, type are the only required fields in
   * entity reference, whereas we need to send fully populated object such that ElasticSearch index
   * has all the details.
   */
  public static List<EntityReference> getEntityReferences(
      List<EntityReference> entities, Include include) {
    if (nullOrEmpty(entities)) {
      return Collections.emptyList();
    }
    List<EntityReference> refs = new ArrayList<>();
    for (EntityReference entityReference : entities) {
      EntityReference entityRef = Entity.getEntityReference(entityReference, include);
      refs.add(entityRef);
    }
    return refs;
  }

  public static String getFilteredFields(String entityType, String fields) {
    // Helper method to filter fields based on what the entity supports
    if (fields == null || fields.isEmpty() || entityType == null) {
      return fields;
    }

    EntityRepository<?> repository = Entity.getEntityRepository(entityType);
    Set<String> allowed = new HashSet<>(repository.getAllowedFields());

    // Always allow these common fields
    allowed.add("owners");
    allowed.add("tags");
    allowed.add("domains");

    // Filter the requested fields to only include those supported by the entity's allowed list
    String[] requestedFields = fields.split(",");
    List<String> validFields = new ArrayList<>();
    for (String field : requestedFields) {
      field = field.trim();
      if (allowed.contains(field)) {
        validFields.add(field);
      }
    }

    return String.join(",", validFields);
  }

  public static void validateProfileSample(String profileSampleType, double profileSampleValue) {
    if (profileSampleType.equals("PERCENTAGE")
        && (profileSampleValue < 0 || profileSampleValue > 100.0)) {
      throw new IllegalArgumentException("Profile sample value must be between 0 and 100");
    }
  }

  @SneakyThrows
  public static String hash(String input) {
    if (input != null) {
      byte[] checksum = MessageDigest.getInstance("MD5").digest(input.getBytes());
      return Hex.encodeHexString(checksum);
    }
    return null;
  }

  public static Column findColumn(List<Column> columns, String columnName) {
    return columns.stream()
        .filter(c -> c.getName().equals(columnName))
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    CatalogExceptionMessage.invalidFieldName("column", columnName)));
  }

  public static Column findColumnWithChildren(List<Column> columns, String columnName) {
    for (Column column : columns) {
      if (column.getFullyQualifiedName().equals(columnName)) {
        return column;
      }
      if (column.getChildren() != null && !column.getChildren().isEmpty()) {
        try {
          return findColumnWithChildren(column.getChildren(), columnName);
        } catch (IllegalArgumentException ignored) {
          // Continue searching in other columns
        }
      }
    }
    throw new IllegalArgumentException(
        CatalogExceptionMessage.invalidFieldName("column", columnName));
  }

  public static <T extends FieldInterface> List<T> getFlattenedEntityField(List<T> fields) {
    List<T> flattenedFields = new ArrayList<>();
    listOrEmpty(fields).forEach(column -> flattenEntityField(column, flattenedFields));
    return flattenedFields;
  }

  private static <T extends FieldInterface> void flattenEntityField(
      T field, List<T> flattenedFields) {
    flattenedFields.add(field);
    List<T> children = (List<T>) field.getChildren();
    for (T child : listOrEmpty(children)) {
      flattenEntityField(child, flattenedFields);
    }
  }

  public static String getCommaSeparatedIdsFromRefs(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(item -> "'" + item.getId().toString() + "'")
        .collect(Collectors.joining(","));
  }

  public static List<EntityReference> mergedInheritedEntityRefs(
      List<EntityReference> entityRefs, List<EntityReference> parentRefs) {
    Set<EntityReference> result = new TreeSet<>(compareEntityReferenceById);
    result.addAll(listOrEmpty(entityRefs));
    // Fetch Unique Reviewers from parent as inherited
    Set<EntityReference> uniqueEntityRefFromParent =
        listOrEmpty(parentRefs).stream()
            .filter(parentReviewer -> !result.contains(parentReviewer))
            .collect(Collectors.toSet());
    uniqueEntityRefFromParent.forEach(reviewer -> reviewer.withInherited(true));

    result.addAll(uniqueEntityRefFromParent);
    return result.stream().toList();
  }

  public static void addDomainQueryParam(
      SecurityContext securityContext, ListFilter filter, String entityType) {
    applyDomainQueryParam(
        securityContext, filter, entityType, () -> listParent(filter, entityType));
  }

  // The parent is only resolved when a navbar selection is actually applied.
  private static void applyDomainQueryParam(
      SecurityContext securityContext,
      ListFilter filter,
      String entityType,
      Supplier<ResourceContextInterface> parent) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (subjectContext.isBot()) {
      return;
    }
    // Domain-only role: admins are exempt; everyone else is restricted to their assigned domains.
    boolean domainRestricted =
        !subjectContext.isAdmin() && subjectContext.hasAnyRole(DOMAIN_ONLY_ACCESS_ROLE);
    if (domainRestricted) {
      List<EntityReference> allowed = subjectContext.getUserDomains();
      if (!nullOrEmpty(allowed)) {
        // The navbar selection narrows within the role's scope; it can never widen past it. Types
        // the pick never narrows (e.g. a task list about an asset) keep the role's full scope.
        EntityReference selected =
            DomainFilterExclusions.isExcluded(entityType)
                ? null
                : resolveSelectedDomain(activeDomain(securityContext));
        boolean selectedAllowed =
            selected != null && allowed.stream().anyMatch(d -> coversDomain(d, selected));
        // A domain covers its sub-domains, as entity access and the search RBAC filter do.
        filter.addQueryParam(
            "domainId", domainsAndSubDomainIds(selectedAllowed ? List.of(selected) : allowed));
        filter.addQueryParam("domainAccessControl", "true");
      } else {
        filter.addQueryParam("domainId", NULL_PARAM);
        filter.addQueryParam("entityType", entityType);
      }
      return;
    }
    applyNavbarDomain(securityContext, filter, entityType, parent);
  }

  /**
   * The navbar domain filter alone, without the domain-only role's access condition, for lists that
   * never enforced domain access (e.g. glossary terms, which are access-checked per entity).
   */
  public static void addNavbarDomainFilter(
      SecurityContext securityContext,
      ListFilter filter,
      String entityType,
      Supplier<ResourceContextInterface> parent) {
    if (!getSubjectContext(securityContext).isBot()) {
      applyNavbarDomain(securityContext, filter, entityType, parent);
    }
  }

  /**
   * As above, for a count computed where no security context is at hand (e.g. a glossary's term
   * count): the selection comes from the request, and there is none on bot or background threads.
   */
  public static void addNavbarDomainFilter(
      ListFilter filter, String entityType, Supplier<ResourceContextInterface> parent) {
    applyNavbarDomain(null, filter, entityType, parent);
  }

  // Global (navbar) domain filter: a view preference that narrows lists to the selected domain and
  // never restricts access, so it applies to admins too.
  private static void applyNavbarDomain(
      SecurityContext securityContext,
      ListFilter filter,
      String entityType,
      Supplier<ResourceContextInterface> parent) {
    EntityReference selected = resolveSelectedDomain(activeDomain(securityContext));
    String selectedFqn = selected == null ? null : selected.getFullyQualifiedName();
    DomainNavFilter.apply(
        filter,
        entityType,
        supportsDomains(entityType),
        selected == null ? null : selected.getId().toString(),
        () -> domainAndSubDomainIds(selected),
        () ->
            nullOrEmpty(selectedFqn)
                ? DomainNavFilter.ParentScope.NONE
                : parentScope(parent.get(), selectedFqn));
  }

  /** The navbar domain filter for a search-backed list (e.g. articles sorted by update time). */
  public static void addNavbarDomainFilter(
      SecurityContext securityContext, SearchListFilter filter, String entityType) {
    if (getSubjectContext(securityContext).isBot()) {
      return;
    }
    EntityReference selected = resolveSelectedDomain(activeDomain(securityContext));
    boolean applies =
        selected != null
            && DomainNavFilter.shouldApply(
                entityType,
                supportsDomains(entityType),
                filter.getQueryParam("domains") != null,
                selected.getId().toString());
    if (applies) {
      filter.addQueryParam(SearchListFilter.NAV_DOMAIN_PARAM, selected.getFullyQualifiedName());
      filter.addQueryParam(
          SearchListFilter.NAV_DOMAIN_KEEPS_UNASSIGNED_PARAM,
          String.valueOf(DomainFilterExclusions.keepsUnassigned(entityType)));
    }
  }

  /**
   * The caller's navbar domain and its sub-domains as ids, or empty when the pick does not narrow
   * {@code entityType}; for lists that build their own query (e.g. a search aggregation).
   */
  public static List<String> navbarDomainIds(SecurityContext securityContext, String entityType) {
    if (getSubjectContext(securityContext).isBot()) {
      return List.of();
    }
    EntityReference selected = resolveSelectedDomain(activeDomain(securityContext));
    boolean applies =
        selected != null
            && DomainNavFilter.shouldApply(
                entityType, supportsDomains(entityType), false, selected.getId().toString());
    return applies ? List.of(domainAndSubDomainIds(selected).split(",")) : List.of();
  }

  /**
   * The caller's navbar domain and its sub-domains as a search query filter, or null with no pick;
   * for reads that query search documents directly (e.g. Data Insights charts).
   */
  public static String navbarDomainSearchFilter(SecurityContext securityContext) {
    if (getSubjectContext(securityContext).isBot()) {
      return null;
    }
    EntityReference selected = resolveSelectedDomain(activeDomain(securityContext));
    if (selected == null || nullOrEmpty(selected.getFullyQualifiedName())) {
      return null;
    }
    String fqn = selected.getFullyQualifiedName();
    Map<String, Object> inSubtree =
        Map.of(
            "bool",
            Map.of(
                "should",
                List.of(
                    Map.of("term", Map.of("domains.fullyQualifiedName", fqn)),
                    Map.of(
                        "prefix", Map.of("domains.fullyQualifiedName", fqn + Entity.SEPARATOR)))));
    return JsonUtils.pojoToJson(Map.of("query", inSubtree));
  }

  /**
   * Ids of the {@code entityType} entities in the caller's navbar domain or its sub-domains, or
   * empty when the pick does not narrow that type; for lists that page their own rows.
   */
  public static Optional<Set<UUID>> navbarDomainMemberIds(
      SecurityContext securityContext, String entityType) {
    List<String> domainIds = navbarDomainIds(securityContext, entityType);
    if (domainIds.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        Entity.getCollectionDAO()
            .relationshipDAO()
            .findToBatch(domainIds, Relationship.HAS.ordinal(), Entity.DOMAIN, entityType)
            .stream()
            .map(row -> UUID.fromString(row.getToId()))
            .collect(Collectors.toSet()));
  }

  // Resolved up front so list queries bind plain ids: planners estimate an id list well, but not a
  // fqnHash LIKE inside the query (e.g. Postgres generic plans then probe every domain asset).
  public static String domainAndSubDomainIds(EntityReference domain) {
    return domainsAndSubDomainIds(List.of(domain));
  }

  private static final int MAX_SUBTREES_PER_REQUEST = 16;

  // One request can build the same list filter many times (the services overview does it per
  // service type), so the resolved subtrees are kept for the request; PerRequestContextCleaner
  // drops them.
  private static final ThreadLocal<Map<String, String>> REQUEST_DOMAIN_SUBTREES =
      ThreadLocal.withInitial(
          () ->
              new java.util.LinkedHashMap<>(MAX_SUBTREES_PER_REQUEST, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                  return size() > MAX_SUBTREES_PER_REQUEST;
                }
              });

  public static void clearRequestDomainSubtrees() {
    REQUEST_DOMAIN_SUBTREES.remove();
  }

  /** The domains and all their sub-domains as comma-separated ids, resolved in one query. */
  static String domainsAndSubDomainIds(List<EntityReference> domains) {
    String key =
        domains.stream()
            .map(domain -> domain.getId() + "=" + domain.getFullyQualifiedName())
            .sorted()
            .collect(Collectors.joining(","));
    return REQUEST_DOMAIN_SUBTREES.get().computeIfAbsent(key, k -> resolveSubtrees(domains));
  }

  private static String resolveSubtrees(List<EntityReference> domains) {
    Set<String> ids = new java.util.LinkedHashSet<>();
    List<String> conditions = new ArrayList<>();
    Map<String, String> bindings = new HashMap<>();
    for (EntityReference domain : domains) {
      ids.add(domain.getId().toString());
      String fqn = domain.getFullyQualifiedName();
      // A domain nested under another listed one is already inside that subtree.
      boolean subtreeRoot =
          !nullOrEmpty(fqn)
              && domains.stream()
                  .noneMatch(
                      other ->
                          other.getFullyQualifiedName() != null
                              && FullyQualifiedName.isParent(fqn, other.getFullyQualifiedName()));
      if (subtreeRoot) {
        int index = bindings.size() / 2;
        String fqnHash = FullyQualifiedName.buildHash(fqn);
        bindings.put("h" + index, fqnHash);
        bindings.put("p" + index, fqnHash + Entity.SEPARATOR + "%");
        conditions.add(String.format("fqnHash = :h%d OR fqnHash LIKE :p%d", index, index));
      }
    }
    if (!conditions.isEmpty()) {
      ids.addAll(
          Entity.getCollectionDAO()
              .domainDAO()
              .listSubtreesIds(String.join(" OR ", conditions), bindings));
    }
    return String.join(",", ids);
  }

  // An allowed domain covers itself and its sub-domains, as domain access does.
  private static boolean coversDomain(EntityReference allowed, EntityReference selected) {
    return allowed.getId().equals(selected.getId())
        || (allowed.getFullyQualifiedName() != null
            && FullyQualifiedName.isParent(
                selected.getFullyQualifiedName(), allowed.getFullyQualifiedName()));
  }

  /** The entity a list is confined to, as identified for its authorization; null if none. */
  private static ResourceContextInterface listParent(ListFilter filter, String entityType) {
    ResourceContextInterface parent = filter.getResourceContext(entityType);
    if (!entityType.equals(parent.getResource())) {
      return parent;
    }
    // entityId may hold several ids (e.g. a quoted id list): then there is no single parent.
    return isSingleId(filter.getQueryParam("entityId")) ? filter.getParentResourceContext() : null;
  }

  private static boolean isSingleId(String id) {
    if (nullOrEmpty(id)) {
      return false;
    }
    try {
      UUID.fromString(id);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** Where {@code parent}'s effective domain (own or inherited) sits relative to the selection. */
  private static DomainNavFilter.ParentScope parentScope(
      ResourceContextInterface parent, String selectedFqn) {
    if (parent == null || nullOrEmpty(selectedFqn)) {
      return DomainNavFilter.ParentScope.NONE;
    }
    try {
      if (parent.getEntity() == null) {
        return DomainNavFilter.ParentScope.UNRESOLVED;
      }
      boolean inSelection =
          listOrEmpty(parent.getDomains()).stream()
              .map(EntityReference::getFullyQualifiedName)
              .anyMatch(
                  fqn ->
                      selectedFqn.equals(fqn)
                          || (fqn != null && fqn.startsWith(selectedFqn + Entity.SEPARATOR)));
      return inSelection
          ? DomainNavFilter.ParentScope.IN_SELECTION
          : DomainNavFilter.ParentScope.OUTSIDE_SELECTION;
    } catch (EntityNotFoundException e) {
      return DomainNavFilter.ParentScope.UNRESOLVED;
    }
  }

  /**
   * The caller's selected domain, resolved once per request by the auth filter from the user's
   * persisted {@code defaultDomain}. Our security context carries its own user's selection, so it
   * wins over the thread-local (e.g. a context built for another user on the same request).
   */
  private static EntityReference activeDomain(SecurityContext securityContext) {
    return securityContext instanceof CatalogSecurityContext catalogSecurityContext
        ? catalogSecurityContext.activeDomain()
        : ActiveDomainContext.getActiveDomain();
  }

  /**
   * A persisted selection may outlive its domain (e.g. the domain was deleted after the pick). A
   * stale reference must fall back to "no selection" rather than scope lists to a domain that no
   * longer exists, which would return nothing.
   */
  private static EntityReference resolveSelectedDomain(EntityReference selected) {
    if (selected == null) {
      return null;
    }
    try {
      return Entity.getEntityReferenceById(Entity.DOMAIN, selected.getId(), NON_DELETED);
    } catch (EntityNotFoundException e) {
      return null;
    }
  }

  private static boolean supportsDomains(String entityType) {
    return Entity.hasEntityRepository(entityType)
        && Entity.getEntityRepository(entityType).isSupportsDomains()
        && isUserFacingData(entityType);
  }

  /**
   * True for entities the platform treats as user-facing data: those whose search index is part of
   * the "all" alias (data assets, services, glossaries, domains, ...). Platform configuration such
   * as custom property types, alerts, apps, bots and policies isn't, so a navbar pick never empties
   * those lists. Without a search registry (e.g. unit tests) the domain support alone decides.
   */
  private static boolean isUserFacingData(String entityType) {
    SearchRepository searchRepository = Entity.getSearchRepository();
    if (searchRepository == null) {
      return true;
    }
    IndexMapping mapping = searchRepository.getIndexMapping(entityType);
    return mapping != null && listOrEmpty(mapping.getParentAliases(null)).contains(ALL_ALIAS);
  }

  /**
   * Restricts a Domain listing to the user's own domains and their sub-domains when the user is
   * domain-restricted (holds {@code DomainOnlyAccessRole}). Domains are not themselves tagged with a
   * domain, so the generic {@link #addDomainQueryParam} filter does not apply to them — this adds a
   * self-referential filter on the Domain entity's id and fully-qualified-name hierarchy. Inert for
   * admins, bots, and users without the role.
   */
  public static void applyDomainSelfRestriction(
      SecurityContext securityContext, ListFilter filter) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (!subjectContext.isAdmin()
        && !subjectContext.isBot()
        && subjectContext.hasAnyRole(DOMAIN_ONLY_ACCESS_ROLE)) {
      List<EntityReference> userDomains = subjectContext.getUserDomains();
      filter.addQueryParam("restrictToDomainIds", getCommaSeparatedIdsFromRefs(userDomains));
      filter.addQueryParam(
          "restrictToDomainFqnHashes", getCommaSeparatedDomainFqnHashes(userDomains));
    }
  }

  /**
   * The domains a {@code DomainOnlyAccessRole} caller may read rows in, with their sub-domains, as
   * comma-separated ids: {@link ListFilter#NULL_PARAM} when the caller has none, so it may read
   * only rows in no domain, and null for callers {@link DomainAccessFilter#shouldApply} leaves
   * alone. For aggregates that cannot take {@link #addDomainQueryParam}. Unlike that method it
   * scopes bots too: the rows it scopes are read one by one through {@code authorizeRequests},
   * which exempts only admins.
   */
  public static String domainOnlyAccessDomainIds(SecurityContext securityContext) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    String domainIds = null;
    if (DomainAccessFilter.shouldApply(subjectContext)) {
      List<EntityReference> userDomains = subjectContext.getUserDomains();
      domainIds = nullOrEmpty(userDomains) ? NULL_PARAM : domainsAndSubDomainIds(userDomains);
    }
    return domainIds;
  }

  // Sentinel owner id that matches no entity_relationship row. Used when an owner filter was
  // requested but nothing resolved, so the filter yields an empty result rather than every entity.
  private static final String NO_MATCH_OWNER_ID = "00000000-0000-0000-0000-000000000000";

  /**
   * Resolves a comma-separated list of owner identifiers to a comma-separated list of ids, so an
   * owner filter can hit the indexed entity_relationship.fromId directly instead of joining
   * user/team tables. A value that is already a UUID is accepted as-is (it is not existence-checked);
   * a name/FQN is resolved to a user or team id, and is dropped if it matches neither. Returns null
   * when the input is blank (no filter); when a non-blank input resolves to nothing, returns a
   * sentinel id that matches no rows so the caller filters to an empty result instead of the full
   * list.
   */
  public static String resolveOwnersToIds(String owners) {
    if (nullOrEmpty(owners)) {
      return null;
    }
    List<String> ids = new ArrayList<>();
    for (String owner : owners.split(",")) {
      String id = resolveOwnerToId(owner.trim());
      if (id != null) {
        ids.add(id);
      }
    }
    return ids.isEmpty() ? NO_MATCH_OWNER_ID : String.join(",", ids);
  }

  private static String resolveOwnerToId(String owner) {
    if (nullOrEmpty(owner)) {
      return null;
    }
    if (isUuid(owner)) {
      return owner;
    }
    EntityReference reference = resolveUserOrTeam(owner);
    return reference == null ? null : reference.getId().toString();
  }

  private static EntityReference resolveUserOrTeam(String name) {
    try {
      return Entity.getEntityReferenceByName(Entity.USER, name, NON_DELETED);
    } catch (EntityNotFoundException userNotFound) {
      try {
        return Entity.getEntityReferenceByName(Entity.TEAM, name, NON_DELETED);
      } catch (EntityNotFoundException teamNotFound) {
        LOG.debug("Owner filter: '{}' did not resolve to a user or team", name);
        return null;
      }
    }
  }

  private static boolean isUuid(String value) {
    try {
      UUID.fromString(value);
      return true;
    } catch (IllegalArgumentException notUuid) {
      return false;
    }
  }

  private static String getCommaSeparatedDomainFqnHashes(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(EntityReference::getFullyQualifiedName)
        .filter(fqn -> !nullOrEmpty(fqn))
        .map(FullyQualifiedName::buildHash)
        .collect(Collectors.joining(","));
  }

  public static String encodeEntityFqn(String fqn) {
    return URLEncoder.encode(fqn.trim(), StandardCharsets.UTF_8).replace("+", "%20");
  }

  /**
   * Improved FQN encoding that is more resilient to double-encoding scenarios
   * such as when URLs pass through email security systems like Outlook SafeLinks.
   * Only encodes characters that are absolutely necessary for URL safety.
   */
  public static String encodeEntityFqnSafe(String fqn) {
    if (fqn == null || fqn.trim().isEmpty()) {
      return "";
    }

    // Only encode characters that are truly problematic in URLs
    // This reduces double-encoding issues with email security systems
    // Note: % must be encoded first to avoid double-encoding
    return fqn.trim()
        .replace("%", "%25") // percent (must be first to avoid double-encoding)
        .replace(" ", "%20") // spaces
        .replace("#", "%23") // hash
        .replace("?", "%3F") // question mark
        .replace("&", "%26") // ampersand
        .replace("+", "%2B") // plus sign
        .replace("=", "%3D") // equals sign
        .replace("/", "%2F") // forward slash (if needed in FQN context)
        .replace("\\", "%5C") // backslash
        .replace("|", "%7C") // pipe
        .replace("\"", "%22") // double quote
        .replace("'", "%27") // single quote
        .replace("<", "%3C") // less than
        .replace(">", "%3E") // greater than
        .replace("[", "%5B") // left bracket
        .replace("]", "%5D") // right bracket
        .replace("{", "%7B") // left brace
        .replace("}", "%7D"); // right brace
  }

  /**
   * Gets the value of a field from an entity using reflection.
   * This method checks if the entity supports the given field and returns its value.
   * If the field is not supported, returns null.
   */
  public static Object getEntityField(EntityInterface<?> entity, String fieldName) {
    if (entity == null || fieldName == null || fieldName.isEmpty()) {
      return null;
    }

    // Convert field name to getter method name (e.g., "retentionPeriod" -> "getRetentionPeriod")
    String methodName = "get" + fieldName.substring(0, 1).toUpperCase() + fieldName.substring(1);

    try {
      Method method = entity.getClass().getMethod(methodName);
      return method.invoke(entity);
    } catch (NoSuchMethodException e) {
      // Field not supported by this entity type
      LOG.debug(
          "Field '{}' not supported by entity type {}",
          fieldName,
          entity.getClass().getSimpleName());
      return null;
    } catch (Exception e) {
      // Other reflection errors
      LOG.debug(
          "Failed to get field '{}' from entity {}: {}",
          fieldName,
          entity.getClass().getSimpleName(),
          e.getMessage());
      return null;
    }
  }

  public static EntityReference validateEntityReference(EntityReference entityReference) {
    return validateEntityReference(entityReference, null);
  }

  public static EntityReference validateEntityReference(
      EntityReference entityReference, String expectedType) {
    if (entityReference == null) {
      throw new IllegalArgumentException("Entity reference must not be null");
    }
    if (entityReference.getId() == null) {
      throw new IllegalArgumentException("Entity reference id must not be null");
    }
    if (nullOrEmpty(entityReference.getType())) {
      throw new IllegalArgumentException("Entity reference type must not be null or empty");
    }
    if (!nullOrEmpty(expectedType) && !expectedType.equals(entityReference.getType())) {
      throw new IllegalArgumentException(
          String.format(
              "Invalid entity type '%s'. Expected '%s'.", entityReference.getType(), expectedType));
    }
    EntityReference ref = Entity.getEntityReference(entityReference, NON_DELETED);
    copy(ref, entityReference);
    return entityReference;
  }

  public static boolean isNullOrEmptyChangeDescription(ChangeDescription changeDescription) {
    if (changeDescription == null) {
      return true;
    }
    return changeDescription.getFieldsAdded().isEmpty()
        && changeDescription.getFieldsUpdated().isEmpty()
        && changeDescription.getFieldsDeleted().isEmpty();
  }

  // Field names of an EntityReference stored on a custom property, per the
  // EntityReference JSON Schema. Either ID or FQN is a valid lookup key alongside TYPE.
  private static final String REF_FIELD_TYPE = "type";
  private static final String REF_FIELD_ID = "id";
  private static final String REF_FIELD_FQN = Entity.FIELD_FULLY_QUALIFIED_NAME;
  private static final String CUSTOM_PROPERTY_ERROR_PREFIX = "Custom property '%s' %s";

  /**
   * Validate a single entity reference stored on an {@code entityReference} custom property and
   * confirm the referenced entity exists. The value must be an object carrying {@code type} plus
   * either {@code id} or {@code fullyQualifiedName}. Throws {@link IllegalArgumentException} with a
   * descriptive message when the reference is malformed or its target cannot be found.
   */
  public static void validateCustomPropertyEntityReference(JsonNode fieldValue, String fieldName) {
    if (fieldValue != null && !fieldValue.isNull()) {
      if (!fieldValue.isObject()) {
        throw new IllegalArgumentException(
            customPropertyError(fieldName, "must be an object with " + referenceShapeHint()));
      }
      resolveEntityReference(fieldValue, fieldName);
    }
  }

  /**
   * Validate an {@code entityReferenceList} custom property: the value must be an array of entity
   * references, each resolvable to an existing entity (see {@link
   * #validateCustomPropertyEntityReference}).
   */
  public static void validateCustomPropertyEntityReferenceList(
      JsonNode fieldValue, String fieldName) {
    if (fieldValue != null && !fieldValue.isNull()) {
      if (!fieldValue.isArray()) {
        throw new IllegalArgumentException(
            customPropertyError(fieldName, "must be an array of entity references"));
      }
      int index = 0;
      for (JsonNode ref : fieldValue) {
        validateReferenceElement(ref, fieldName, index);
        index++;
      }
    }
  }

  private static void validateReferenceElement(JsonNode ref, String fieldName, int index) {
    if (ref == null || ref.isNull()) {
      throw new IllegalArgumentException(
          customPropertyError(
              fieldName, "must contain only non-null entity references at index " + index));
    }
    if (!ref.isObject()) {
      throw new IllegalArgumentException(
          customPropertyError(
              fieldName,
              "must contain only objects with " + referenceShapeHint() + " at index " + index));
    }
    resolveEntityReference(ref, fieldName);
  }

  private static void resolveEntityReference(JsonNode ref, String fieldName) {
    String type =
        requireText(
            ref.get(REF_FIELD_TYPE), fieldName, "reference requires " + referenceShapeHint());
    JsonNode idNode = ref.get(REF_FIELD_ID);
    JsonNode fqnNode = ref.get(REF_FIELD_FQN);
    if (hasText(idNode)) {
      resolveReferenceById(type, idNode.asText(), fieldName);
    } else if (hasText(fqnNode)) {
      EntityReference resolved = resolveReferenceByName(type, fqnNode.asText(), fieldName);
      // Stored values are matched by id downstream, so a name-only reference is completed here.
      ((ObjectNode) ref).put(REF_FIELD_ID, resolved.getId().toString());
    } else {
      throw new IllegalArgumentException(
          customPropertyError(
              fieldName,
              String.format(
                  "reference requires either '%s' or '%s'", REF_FIELD_ID, REF_FIELD_FQN)));
    }
  }

  private static void resolveReferenceById(String type, String idText, String fieldName) {
    UUID id = parseReferenceId(idText, fieldName);
    try {
      Entity.getEntityReferenceById(type, id, NON_DELETED);
    } catch (EntityNotFoundException e) {
      throw new IllegalArgumentException(missingReferenceError(fieldName, type, idText), e);
    }
  }

  private static EntityReference resolveReferenceByName(String type, String fqn, String fieldName) {
    try {
      return Entity.getEntityReferenceByName(type, fqn, NON_DELETED);
    } catch (EntityNotFoundException e) {
      throw new IllegalArgumentException(missingReferenceError(fieldName, type, fqn), e);
    }
  }

  /**
   * Completes name-only references with the id of the entity they name, without validating them,
   * so an update that echoes a stored value compares equal to it by id. Names that resolve to
   * nothing are left as they are for the validator to reject if the field changed.
   */
  public static void fillCustomPropertyReferenceIds(JsonNode value) {
    if (value == null || value.isNull()) {
      return;
    }
    if (value.isArray()) {
      value.forEach(EntityUtil::fillReferenceId);
    } else {
      fillReferenceId(value);
    }
  }

  private static void fillReferenceId(JsonNode ref) {
    boolean nameOnly =
        ref.isObject()
            && !hasText(ref.get(REF_FIELD_ID))
            && hasText(ref.get(REF_FIELD_TYPE))
            && hasText(ref.get(REF_FIELD_FQN));
    if (nameOnly) {
      lookUpReferenceByName(ref.get(REF_FIELD_TYPE).asText(), ref.get(REF_FIELD_FQN).asText())
          .ifPresent(id -> ((ObjectNode) ref).put(REF_FIELD_ID, id.toString()));
    }
  }

  private static Optional<UUID> lookUpReferenceByName(String type, String fqn) {
    try {
      return Optional.of(Entity.getEntityReferenceByName(type, fqn, ALL).getId());
    } catch (EntityNotFoundException | IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static UUID parseReferenceId(String idText, String fieldName) {
    UUID id;
    try {
      id = UUID.fromString(idText);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          customPropertyError(
              fieldName, String.format("reference has an invalid '%s': %s", REF_FIELD_ID, idText)));
    }
    return id;
  }

  private static boolean hasText(JsonNode node) {
    return node != null && !node.isNull() && !node.asText().isEmpty();
  }

  private static String requireText(JsonNode node, String fieldName, String requirement) {
    if (!hasText(node)) {
      throw new IllegalArgumentException(customPropertyError(fieldName, requirement));
    }
    return node.asText();
  }

  private static String referenceShapeHint() {
    return String.format(
        "'%s' and either '%s' or '%s'", REF_FIELD_TYPE, REF_FIELD_ID, REF_FIELD_FQN);
  }

  private static String customPropertyError(String fieldName, String detail) {
    return String.format(CUSTOM_PROPERTY_ERROR_PREFIX, fieldName, detail);
  }

  private static String missingReferenceError(String fieldName, String type, String key) {
    return String.format(
        "Custom property '%s' references %s '%s' that does not exist", fieldName, type, key);
  }
}
