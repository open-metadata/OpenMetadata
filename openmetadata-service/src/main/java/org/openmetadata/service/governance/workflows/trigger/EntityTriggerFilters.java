package org.openmetadata.service.governance.workflows.trigger;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.read.DeclaredFields;

/**
 * The filters a trigger judges on the entity at its event, in the order they are judged, and the
 * fields they read. The dispatcher's index and the trigger's filter task both build them here, so
 * the two cannot judge a declaration differently.
 */
public final class EntityTriggerFilters {
  private EntityTriggerFilters() {}

  /** Include and exclude, a glossary term's property removal, then the JSON logic filter. */
  public static List<TriggerFilter> of(
      String entityType, List<String> include, List<String> exclude, String filterLogic) {
    List<TriggerFilter> filters = new ArrayList<>();
    filters.add(new FieldTriggerFilter(entityType, include, exclude));
    if (Entity.GLOSSARY_TERM.equals(entityType)) {
      filters.add(new PropertyRemovalTriggerFilter());
    }
    filters.add(new JsonLogicTriggerFilter(filterLogic));
    return List.copyOf(filters);
  }

  /** The fields the filters read of the entity, besides the change. */
  public static DeclaredFields fieldsRead(String filterLogic) {
    return DeclaredFields.fromRules(filterLogic)
        .and(DeclaredFields.of(List.of(PropertyRemovalTriggerFilter.EFFECTIVE_PROPERTIES)));
  }
}
