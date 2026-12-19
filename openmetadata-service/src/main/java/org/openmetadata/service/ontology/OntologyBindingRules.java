package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.sql.TypedValues;
import org.openmetadata.service.util.ChildFieldResolver;

public final class OntologyBindingRules {
  public static final int MAX_ASSET_COLUMNS = 100;
  public static final int MAX_CONCEPT_COLUMNS = 500;
  public static final int MAX_KEY_COLUMNS = 16;
  public static final int MAX_JOIN_PAIRS = 16;
  public static final int MAX_FILTER_VALUES = TypedValues.MAX_LIST_VALUES;
  public static final int MAX_FILTER_TEXT_LENGTH = TypedValues.MAX_TEXT_LENGTH;
  private static final int MAX_PATH_DEPTH = 32;
  private static final int MAX_SEGMENT_LENGTH = 256;
  static final long MAX_REVISION = 9_007_199_254_740_991L;
  private static final Set<OntologyPropertyKind> BINDABLE_KINDS =
      Set.of(OntologyPropertyKind.DATA, OntologyPropertyKind.OBJECT);

  private OntologyBindingRules() {}

  public static void requireRevision(final Long revision) {
    if (revision == null || revision < 0 || revision > MAX_REVISION) {
      throw new BadRequestException(
          "A nonnegative, exactly representable binding revision is required");
    }
  }

  public static void validate(final OntologyAssetBinding asset) {
    if (asset == null || asset.getAssetId() == null || asset.getAssetType() == null) {
      throw new BadRequestException("A supported asset type and UUID are required");
    }
    final var columns = listOrEmpty(asset.getColumns());
    if (columns.size() > MAX_ASSET_COLUMNS
        || (!columns.isEmpty() && asset.getAssetType() != OntologyBindingAssetType.TABLE)) {
      throw new BadRequestException(
          "Only tables support column bindings, with at most 100 per asset");
    }
    columns.forEach(OntologyBindingRules::validateColumn);
    if (columns.stream().map(ColumnKey::of).distinct().count() != columns.size()) {
      throw new BadRequestException("Duplicate property and column bindings are not allowed");
    }
    validateRecordMapping(asset);
  }

  /** One property bound to one column. Two bindings of the pair differ at most in their join. */
  private record ColumnKey(UUID propertyId, List<String> columnPath) {
    private static ColumnKey of(final OntologyColumnBinding binding) {
      return new ColumnKey(binding.getPropertyId(), binding.getColumnPath());
    }
  }

  private static void validateColumn(final OntologyColumnBinding binding) {
    if (binding == null || binding.getPropertyId() == null) {
      throw new BadRequestException("A column binding requires a property UUID");
    }
    requireColumnPath(binding.getColumnPath());
    if (binding.getJoin() != null) {
      validateJoin(binding.getJoin());
    }
  }

  private static void validateJoin(final OntologyColumnJoin join) {
    final var pairs = listOrEmpty(join.getOn());
    if (join.getTargetAssetId() == null
        || join.getStatus() == null
        || pairs.isEmpty()
        || pairs.size() > MAX_JOIN_PAIRS
        || pairs.stream().anyMatch(Objects::isNull)
        || new HashSet<>(pairs).size() != pairs.size()) {
      throw new BadRequestException(
          "A join requires a target table, a status and 1 to 16 distinct column pairs");
    }
    pairs.forEach(OntologyBindingRules::validatePair);
  }

  private static void validatePair(final OntologyJoinColumnPair pair) {
    requireColumnPath(pair.getChild());
    requireColumnPath(pair.getParent());
  }

  private static void validateRecordMapping(final OntologyAssetBinding asset) {
    final var key = listOrEmpty(asset.getSubjectKey());
    final boolean mapped =
        asset.getRole() != null || !key.isEmpty() || asset.getRowFilter() != null;
    if (mapped && asset.getAssetType() != OntologyBindingAssetType.TABLE) {
      throw new BadRequestException(
          "Only table bindings take a role, a subject key or a row filter");
    }
    validateSubjectKey(asset.getRole(), key);
    if (asset.getRowFilter() != null) {
      validateRowFilter(asset.getRowFilter());
    }
  }

  private static void validateSubjectKey(
      final OntologyBindingRole role, final List<List<String>> key) {
    if ((role == null) != key.isEmpty()) {
      throw new BadRequestException(
          "A role and a subject key are set together. A binding with a role names its key columns, and a binding without a role names none");
    }
    if (key.size() > MAX_KEY_COLUMNS || new HashSet<>(key).size() != key.size()) {
      throw new BadRequestException("A subject key takes 1 to 16 distinct columns");
    }
    key.forEach(OntologyBindingRules::requireColumnPath);
  }

  private static void validateRowFilter(final OntologyRowFilter filter) {
    if (filter.getOperator() == null) {
      throw new BadRequestException("A row filter requires a column and a supported operator");
    }
    requireColumnPath(filter.getColumn());
    final Object value = filter.getValue();
    final boolean valid =
        switch (filter.getOperator()) {
          case IS_NULL, IS_NOT_NULL -> value == null;
          case IN -> isFilterList(value);
          case EQUALS,
              NOT_EQUALS,
              LESS_THAN,
              LESS_THAN_OR_EQUALS,
              GREATER_THAN,
              GREATER_THAN_OR_EQUALS -> isFilterScalar(value);
        };
    if (!valid) {
      throw new BadRequestException(
          "A row filter compares with a string of at most 1024 characters, a number or a boolean. `in` takes a list of 1 to 100 of them, and `isNull` and `isNotNull` take no value");
    }
  }

  private static boolean isFilterList(final Object value) {
    return value instanceof List<?> values
        && !values.isEmpty()
        && values.size() <= MAX_FILTER_VALUES
        && values.stream().allMatch(OntologyBindingRules::isFilterScalar);
  }

  private static boolean isFilterScalar(final Object value) {
    return value instanceof Number
        || value instanceof Boolean
        || (value instanceof String text
            && text.length() <= MAX_FILTER_TEXT_LENGTH
            && text.indexOf('\u0000') < 0);
  }

  private static void requireColumnPath(final List<String> columnPath) {
    final var path = listOrEmpty(columnPath);
    if (path.isEmpty()
        || path.size() > MAX_PATH_DEPTH
        || path.stream().anyMatch(OntologyBindingRules::invalidSegment)) {
      throw new BadRequestException(
          "Column paths require 1 to 32 nonblank name segments of at most 256 characters");
    }
  }

  private static boolean invalidSegment(final String segment) {
    return segment == null
        || segment.isBlank()
        || segment.length() > MAX_SEGMENT_LENGTH
        || segment.codePoints().anyMatch(Character::isISOControl);
  }

  /** Column bindings compare as a set, so resending them in another order is the same binding. */
  public static boolean sameColumns(
      final List<OntologyColumnBinding> stored, final List<OntologyColumnBinding> requested) {
    return new HashSet<>(listOrEmpty(stored)).equals(new HashSet<>(listOrEmpty(requested)));
  }

  /**
   * Whether a write would leave the stored binding as it is. Such a write is a no-op. It commits no
   * revision and is checked against no rule.
   */
  public static boolean sameBinding(final BindingRow stored, final OntologyAssetBinding requested) {
    return stored.assetType() == requested.getAssetType()
        && sameColumns(stored.columns(), requested.getColumns())
        && stored.role() == requested.getRole()
        && listOrEmpty(stored.subjectKey()).equals(listOrEmpty(requested.getSubjectKey()))
        && Objects.equals(stored.rowFilter(), requested.getRowFilter());
  }

  /** The revision a changed write commits, or 409 when the writer did not see the current one. */
  public static long nextRevision(final long current, final long expected) {
    if (current != expected || current == MAX_REVISION) {
      throw new ClientErrorException(
          "Concept bindings changed; reload before editing", Response.Status.CONFLICT);
    }
    return current + 1;
  }

  public static void requireColumnCapacity(final int boundColumns) {
    if (boundColumns > MAX_CONCEPT_COLUMNS) {
      throw new BadRequestException("Concept bindings exceed the 500 column limit");
    }
  }

  public static Column resolveColumn(final Table table, final List<String> path) {
    final List<Column> resolved = resolveColumnPath(table, path);
    return resolved.isEmpty() ? null : resolved.getLast();
  }

  /**
   * The columns from a top-level column down to the one {@code path} names, one for each segment,
   * or an empty list when a segment names no column.
   */
  public static List<Column> resolveColumnPath(final Table table, final List<String> path) {
    final List<Column> resolved = new ArrayList<>();
    List<? extends FieldInterface> candidates = ChildFieldResolver.childrenOf(table, Entity.TABLE);
    for (final String segment : path) {
      final FieldInterface selected =
          candidates.stream()
              .filter(column -> segment.equals(column.getName()))
              .findFirst()
              .orElse(null);
      if (!(selected instanceof Column column)) {
        return List.of();
      }
      resolved.add(column);
      candidates = listOrEmpty(column.getChildren());
    }
    return resolved;
  }

  /**
   * A column bound to an OBJECT property says where its related records live, so it carries a join.
   * A column bound to a DATA property holds the values themselves and carries none.
   */
  public static void requireJoinFor(
      final OntologyProperty property, final OntologyColumnBinding binding) {
    final boolean relation = property.getKind() == OntologyPropertyKind.OBJECT;
    if (relation && binding.getJoin() == null) {
      throw new BadRequestException(
          "A column bound to an OBJECT property requires a join to the table that holds the related records");
    }
    if (!relation && binding.getJoin() != null) {
      throw new BadRequestException("Only a column bound to an OBJECT property takes a join");
    }
  }

  /**
   * A DATA property binds the column that holds its values. An OBJECT property binds a foreign-key
   * column that refers to the target concept's identifier column, which SQL generation joins on.
   */
  public static boolean isApplicable(
      final OntologyConcept concept, final OntologyProperty property, final Set<String> ancestors) {
    return !Boolean.TRUE.equals(property.getDeleted())
        && BINDABLE_KINDS.contains(property.getKind())
        && concept.getOntology().getId().equals(property.getOntology().getId())
        && listOrEmpty(property.getDomain()).stream()
            .anyMatch(iri -> ancestors.contains(iri.toString()));
  }
}
