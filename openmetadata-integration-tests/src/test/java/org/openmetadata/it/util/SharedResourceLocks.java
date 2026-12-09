package org.openmetadata.it.util;

public final class SharedResourceLocks {
  public static final String APP_RUN_RECORDS = "appRunRecords";
  public static final String GLOSSARY_TERM_RELATION_SETTINGS = "glossaryTermRelationSettings";
  public static final String OPEN_LINEAGE_SETTINGS = "openLineageSettings";

  /**
   * Every toggle of {@code /v1/rbac/preferences}. The endpoint compare-and-sets the whole document,
   * so two classes writing any toggles at once refuse each other's write, and a class that restores
   * what it saved can undo another's switch.
   */
  public static final String RBAC_PREFERENCES = "rbacPreferences";

  public static final String SEARCH_SETTINGS = "searchSettings";
  public static final String TABLE_COLUMN_CUSTOM_PROPERTIES = "customProperties:tableColumn";
  public static final String TOPIC_FIELD_CUSTOM_PROPERTIES = "customProperties:topicField";

  /** The 2.1.0 custom-property reference migration scans the whole shared database. */
  public static final String CUSTOM_PROPERTY_REFERENCE_MIGRATION =
      "migration:customPropertyReferences";

  private SharedResourceLocks() {}
}
