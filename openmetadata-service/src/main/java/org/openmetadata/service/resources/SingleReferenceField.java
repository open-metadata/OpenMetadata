package org.openmetadata.service.resources;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * A field that names one other entity, such as the folder something is in. An entity also names the
 * ones it was moved from and to, in the description of its latest change.
 */
public record SingleReferenceField<T extends EntityInterface<?>>(
    String name, Function<T, EntityReference> getter, BiConsumer<T, EntityReference> setter) {

  List<EntityReference> namedBy(T entity) {
    Stream<EntityReference> changed =
        changesOf(entity).flatMap(SingleReferenceField::allChanges).flatMap(this::namedBy);
    return Stream.concat(Stream.ofNullable(getter.apply(entity)), changed).toList();
  }

  void clear(T entity, Set<UUID> hidden) {
    EntityReference current = getter.apply(entity);
    if (current != null && hidden.contains(current.getId())) {
      setter.accept(entity, null);
    }
    changesOf(entity).forEach(changes -> clear(changes, hidden));
  }

  private void clear(ChangeDescription changes, Set<UUID> hidden) {
    changes.setFieldsAdded(shown(changes.getFieldsAdded(), hidden));
    changes.setFieldsUpdated(shown(changes.getFieldsUpdated(), hidden));
    changes.setFieldsDeleted(shown(changes.getFieldsDeleted(), hidden));
  }

  private List<FieldChange> shown(List<FieldChange> changes, Set<UUID> hidden) {
    return listOrEmpty(changes).stream()
        .filter(change -> namedBy(change).map(EntityReference::getId).noneMatch(hidden::contains))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private Stream<EntityReference> namedBy(FieldChange change) {
    return name.equals(change.getName())
        ? Stream.concat(
                Stream.ofNullable(change.getOldValue()), Stream.ofNullable(change.getNewValue()))
            .map(SingleReferenceField::toReference)
        : Stream.empty();
  }

  /** A change holds a reference as JSON text. */
  private static EntityReference toReference(Object value) {
    return value instanceof String json
        ? JsonUtils.readValue(json, EntityReference.class)
        : JsonUtils.convertValue(value, EntityReference.class);
  }

  private static Stream<ChangeDescription> changesOf(EntityInterface<?> entity) {
    return Stream.concat(
        Stream.ofNullable(entity.getChangeDescription()),
        Stream.ofNullable(entity.getIncrementalChangeDescription()));
  }

  private static Stream<FieldChange> allChanges(ChangeDescription changes) {
    return Stream.of(
            changes.getFieldsAdded(), changes.getFieldsUpdated(), changes.getFieldsDeleted())
        .flatMap(entries -> listOrEmpty(entries).stream());
  }
}
