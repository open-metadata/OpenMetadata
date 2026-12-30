package org.openmetadata.service.search.indexes;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.FieldVisibility;

public class UserIndex implements SearchIndex {
  final User user;
  final Set<String> excludeFields =
      Set.of("owns", "follows", "authenticationMechanism", "profile.subscription");

  public UserIndex(User user) {
    this.user = user;
  }

  @Override
  public Set<String> getRequiredReindexFields() {
    Set<String> fields = new HashSet<>(SearchIndex.super.getRequiredReindexFields());
    fields.add("teams");
    fields.add("roles");
    fields.add("inheritedRoles");
    fields.add("lastLoginTime");
    fields.add("lastActivityTime");
    return java.util.Collections.unmodifiableSet(fields);
  }

  @Override
  public Object getEntity() {
    return user;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.USER;
  }

  @Override
  public Set<String> getExcludedFields() {
    return excludeFields;
  }

  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    if (user.getIsBot() == null) {
      doc.put("isBot", false);
    }
    return doc;
  }

  /** Every caller matches on email; only admins and bots read it back (FieldVisibility). */
  public static Map<String, Float> getFields() {
    Map<String, Float> fields = SearchIndex.getDefaultFields();
    fields.put(FieldVisibility.EMAIL_FIELD, 5.0f);
    fields.put(FieldVisibility.EMAIL_FIELD + ".keyword", 10.0f);
    return fields;
  }
}
