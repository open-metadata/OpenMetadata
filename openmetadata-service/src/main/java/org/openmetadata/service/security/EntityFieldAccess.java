package org.openmetadata.service.security;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * Entity fields that need a view operation of their own. A read returns the entity without such a
 * field, and without the change entries that carry its values, when the caller lacks that
 * operation; a write that touches the field needs it as well. Today that is the custom property
 * values, which need ViewCustomFields
 * (ADR:2026-11-17-custom-property-values-need-view-custom-fields).
 */
public final class EntityFieldAccess {
  private record RestrictedField(
      String name,
      MetadataOperation operation,
      Predicate<EntityInterface<?>> present,
      Consumer<EntityInterface<?>> clear) {}

  private static final List<RestrictedField> RESTRICTED_FIELDS =
      List.of(
          new RestrictedField(
              Entity.FIELD_EXTENSION,
              MetadataOperation.VIEW_CUSTOM_FIELDS,
              entity -> entity.getExtension() != null,
              entity -> entity.setExtension(null)));

  private final ViewPermissionFilter viewFilter;

  public EntityFieldAccess(ViewPermissionFilter viewFilter) {
    this.viewFilter = viewFilter;
  }

  /** The view operations a patch needs for the restricted fields it reads or writes. */
  public static Set<MetadataOperation> patchOperations(JsonPatch patch) {
    List<String> locations = JsonPatchUtils.touchedLocations(patch);
    return RESTRICTED_FIELDS.stream()
        .filter(
            field ->
                locations.stream()
                    .anyMatch(location -> JsonPatchUtils.isAtOrUnder(location, "/" + field.name())))
        .map(RestrictedField::operation)
        .collect(Collectors.toSet());
  }

  /** The view operations a full update needs for the restricted fields {@code entity} carries. */
  public static Set<MetadataOperation> updateOperations(EntityInterface<?> entity) {
    return RESTRICTED_FIELDS.stream()
        .filter(field -> field.present().test(entity))
        .map(RestrictedField::operation)
        .collect(Collectors.toSet());
  }

  /** Leaves out of each of {@code rows} the restricted fields the caller may not view on it. */
  public <T extends EntityInterface<?>> void leaveOut(
      SecurityContext securityContext,
      String entityType,
      EntityRepository<T> repository,
      List<T> rows) {
    hiddenFields(securityContext, entityType, repository, rows)
        .forEach((row, fields) -> leaveOut(row, fields));
  }

  /**
   * The restricted fields the caller may not view, for each of {@code rows} that carries one. The
   * decision is made on authorization copies of the rows, since a response may have been trimmed of
   * the fields a policy reads (e.g. owners). A row whose check fails hides its fields.
   */
  public <T extends EntityInterface<?>> Map<T, Set<String>> hiddenFields(
      SecurityContext securityContext,
      String entityType,
      EntityRepository<T> repository,
      List<T> rows) {
    Map<T, Set<String>> hidden = new IdentityHashMap<>();
    for (RestrictedField field : restrictedFields(repository)) {
      List<T> carrying = listOrEmpty(rows).stream().filter(row -> carries(row, field)).toList();
      if (!carrying.isEmpty() && mayBeDenied(securityContext, entityType, field)) {
        Set<UUID> shown = permittedIds(securityContext, entityType, repository, carrying, field);
        carrying.stream()
            .filter(row -> !shown.contains(row.getId()))
            .forEach(row -> hidden.computeIfAbsent(row, r -> new HashSet<>()).add(field.name()));
      }
    }
    return hidden;
  }

  /**
   * The restricted fields the caller may not view on the entity {@code context} describes, for
   * responses decided once for one entity, such as its versions.
   */
  public Set<String> hiddenFields(
      SecurityContext securityContext,
      String entityType,
      EntityRepository<?> repository,
      ResourceContextInterface context) {
    return restrictedFields(repository).stream()
        .filter(field -> mayBeDenied(securityContext, entityType, field))
        .filter(
            field ->
                !viewFilter.isPermitted(
                    securityContext, entityType, List.of(field.operation()), context))
        .map(RestrictedField::name)
        .collect(Collectors.toSet());
  }

  /** Clears {@code fields} on {@code entity} and drops the change entries that carry them. */
  public static void leaveOut(EntityInterface<?> entity, Set<String> fields) {
    RESTRICTED_FIELDS.stream()
        .filter(field -> fields.contains(field.name()))
        .forEach(field -> field.clear().accept(entity));
    leaveOut(entity.getChangeDescription(), fields);
    leaveOut(entity.getIncrementalChangeDescription(), fields);
  }

  /** Drops the entries of {@code change} that carry the values of {@code fields}. */
  public static void leaveOut(ChangeDescription change, Set<String> fields) {
    if (change != null) {
      change.setFieldsAdded(without(change.getFieldsAdded(), fields));
      change.setFieldsUpdated(without(change.getFieldsUpdated(), fields));
      change.setFieldsDeleted(without(change.getFieldsDeleted(), fields));
    }
  }

  private static List<RestrictedField> restrictedFields(EntityRepository<?> repository) {
    Set<String> allowed = repository.getAllowedFields();
    return RESTRICTED_FIELDS.stream()
        .filter(field -> allowed != null && allowed.contains(field.name()))
        .toList();
  }

  private static boolean mayBeDenied(
      SecurityContext securityContext, String entityType, RestrictedField field) {
    return RowDecisionGate.mayDiffer(
        getSubjectContext(securityContext), entityType, List.of(field.operation()));
  }

  private <T extends EntityInterface<?>> Set<UUID> permittedIds(
      SecurityContext securityContext,
      String entityType,
      EntityRepository<T> repository,
      List<T> rows,
      RestrictedField field) {
    List<T> copies =
        repository.get(
            null,
            rows.stream().map(T::getId).distinct().toList(),
            ResourceContext.authorizationFields(repository),
            Include.ALL);
    return viewFilter
        .retainPermitted(
            securityContext, entityType, repository, copies, List.of(field.operation()))
        .stream()
        .map(EntityInterface::getId)
        .collect(Collectors.toSet());
  }

  private static boolean carries(EntityInterface<?> entity, RestrictedField field) {
    Set<String> name = Set.of(field.name());
    return field.present().test(entity)
        || carries(entity.getChangeDescription(), name)
        || carries(entity.getIncrementalChangeDescription(), name);
  }

  private static boolean carries(ChangeDescription change, Set<String> fields) {
    return change != null
        && Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
            .flatMap(entries -> listOrEmpty(entries).stream())
            .anyMatch(entry -> isEntryOf(entry, fields));
  }

  private static List<FieldChange> without(List<FieldChange> entries, Set<String> fields) {
    return listOrEmpty(entries).stream()
        .filter(entry -> !isEntryOf(entry, fields))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  /** A change entry of a field is named after it, or after one of its parts ({@code field.x}). */
  private static boolean isEntryOf(FieldChange entry, Set<String> fields) {
    String name = entry.getName();
    return name != null
        && fields.stream().anyMatch(field -> name.equals(field) || name.startsWith(field + "."));
  }
}
