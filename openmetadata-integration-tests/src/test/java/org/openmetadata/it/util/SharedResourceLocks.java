package org.openmetadata.it.util;

public final class SharedResourceLocks {
  public static final String APP_RUN_RECORDS = "appRunRecords";
  public static final String GLOSSARY_TERM_RELATION_SETTINGS = "glossaryTermRelationSettings";
  public static final String OPEN_LINEAGE_SETTINGS = "openLineageSettings";

  /** The List APIs toggle of {@code /v1/rbac/preferences}, which every listing reads. */
  public static final String RBAC_LIST_APIS = "rbacPreferences:listApis";

  public static final String SEARCH_SETTINGS = "searchSettings";
  public static final String TABLE_COLUMN_CUSTOM_PROPERTIES = "customProperties:tableColumn";
  public static final String TOPIC_FIELD_CUSTOM_PROPERTIES = "customProperties:topicField";

  /** The 2.1.0 custom-property reference migration scans the whole shared database. */
  public static final String CUSTOM_PROPERTY_REFERENCE_MIGRATION =
      "migration:customPropertyReferences";

  /**
   * Native-ontology imports and the hard deletes that clean them up deadlock one another on
   * MySQL's shared definition tables when they overlap, more often than the deadlock retry absorbs.
   */
  public static final String NATIVE_ONTOLOGY_IMPORTS = "nativeOntologyImports";

  private SharedResourceLocks() {}
}
