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

  /**
   * Approval-holding (Enforce) workflows: each adds a gating rule and a signal subscriber for its
   * entity type, and the classes that deploy them assert on the rules and requests they own.
   */
  public static final String GOVERNANCE_HOOK_WORKFLOWS = "governanceHookWorkflows";

  /** Runs of the seeded SearchIndexingApplication, whose latest run record every trigger reads. */
  public static final String SEARCH_INDEX_APP = "SEARCH_INDEX_APP";

  /** The static AWSSecretsManager instance, which its LocalStack test resets for each method. */
  public static final String AWS_SECRETS_MANAGER = "awsSecretsManager";

  /** The static AWSSSMSecretsManager instance, which its LocalStack test resets for each method. */
  public static final String AWS_SSM_SECRETS_MANAGER = "awsSsmSecretsManager";

  /** The vector embedding handler registered on the server's entity lifecycle dispatcher. */
  public static final String VECTOR_LIFECYCLE_HANDLER = "vectorLifecycleHandler";

  /** An alert reconcile round repairs the job and trigger of every alert on the server. */
  public static final String ALERT_RECONCILER = "alertReconciler";

  /** The 2.1.0 webhook secrets data steps rewrite every alert, user and team row in legacy form. */
  public static final String WEBHOOK_SECRETS_MIGRATION = "migration:webhookSecrets";

  /** The shared Data Insights snapshot streams, their aliases and the capture checkpoints. */
  public static final String DATA_INSIGHTS_STREAMS = "dataInsightsStreams";

  /** Whether MCP answers at all: the MCP app and the MCP configuration setting. */
  public static final String MCP_AVAILABILITY = "mcpAvailability";

  /** The policies attached to the seeded DataSteward role. */
  public static final String DATA_STEWARD_ROLE_POLICIES = "role:DataSteward:policies";

  /** The seeded Data Consumer SPARQL grant and the latest RdfIndexApp run that gate agent SPARQL. */
  public static final String RDF_AGENT_SPARQL_ACCESS = "rdfAgentSparqlAccess";

  /** The in-process {@code rdf.dereferenceableIris} setting the LOD endpoint reads. */
  public static final String RDF_DEREFERENCEABLE_IRIS = "rdfConfig:dereferenceableIris";

  private SharedResourceLocks() {}
}
