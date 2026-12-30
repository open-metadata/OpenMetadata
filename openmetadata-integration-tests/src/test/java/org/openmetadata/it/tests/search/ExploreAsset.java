package org.openmetadata.it.tests.search;

import java.util.Locale;
import java.util.function.Function;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.service.Entity;

/** The Explore asset types {@link SearchAssetFixtures} can create, with their REST collection. */
enum ExploreAsset {
  TABLE(Entity.TABLE, "tables", SearchAssetFixtures::createTable),
  STORED_PROCEDURE(
      Entity.STORED_PROCEDURE, "storedProcedures", SearchAssetFixtures::createStoredProcedure),
  DATABASE(Entity.DATABASE, "databases", SearchAssetFixtures::createDatabase),
  DATABASE_SCHEMA(Entity.DATABASE_SCHEMA, "databaseSchemas", SearchAssetFixtures::createSchema),
  DASHBOARD(Entity.DASHBOARD, "dashboards", SearchAssetFixtures::createDashboard),
  DASHBOARD_DATA_MODEL(
      Entity.DASHBOARD_DATA_MODEL,
      "dashboard/datamodels",
      ExploreAssetCreators::createDashboardDataModel),
  CHART(Entity.CHART, "charts", ExploreAssetCreators::createChart),
  PIPELINE(Entity.PIPELINE, "pipelines", SearchAssetFixtures::createPipeline),
  TOPIC(Entity.TOPIC, "topics", SearchAssetFixtures::createTopic),
  ML_MODEL(Entity.MLMODEL, "mlmodels", SearchAssetFixtures::createMlModel),
  CONTAINER(Entity.CONTAINER, "containers", SearchAssetFixtures::createContainer),
  SEARCH_INDEX(Entity.SEARCH_INDEX, "searchIndexes", ExploreAssetCreators::createSearchIndex),
  GLOSSARY_TERM(Entity.GLOSSARY_TERM, "glossaryTerms", SearchAssetFixtures::createGlossaryTerm),
  TAG(Entity.TAG, "tags", SearchAssetFixtures::createTag),
  API_COLLECTION(Entity.API_COLLECTION, "apiCollections", SearchAssetFixtures::createApiCollection),
  API_ENDPOINT(Entity.API_ENDPOINT, "apiEndpoints", SearchAssetFixtures::createApiEndpoint),
  METRIC(Entity.METRIC, "metrics", SearchAssetFixtures::createMetric),
  DATA_PRODUCT(Entity.DATA_PRODUCT, "dataProducts", SearchAssetFixtures::createDataProduct),
  DIRECTORY(Entity.DIRECTORY, "drives/directories", ExploreAssetCreators::createDirectory),
  FILE(Entity.FILE, "drives/files", ExploreAssetCreators::createFile),
  SPREADSHEET(Entity.SPREADSHEET, "drives/spreadsheets", ExploreAssetCreators::createSpreadsheet),
  WORKSHEET(Entity.WORKSHEET, "drives/worksheets", ExploreAssetCreators::createWorksheet),
  PAGE(Entity.PAGE, "contextCenter/pages", ExploreAssetCreators::createPage);

  final String entityType;
  final String collection;
  private final Function<TestNamespace, EntityInterface<?>> creator;

  ExploreAsset(
      String entityType, String collection, Function<TestNamespace, EntityInterface<?>> creator) {
    this.entityType = entityType;
    this.collection = collection;
    this.creator = creator;
  }

  EntityInterface<?> create(TestNamespace ns) {
    return creator.apply(ns);
  }

  /** The value Explore's Data Assets filter sends: the lowercase-normalised entityType. */
  String filterValue() {
    return entityType.toLowerCase(Locale.ROOT);
  }
}
