package org.openmetadata.it.tests.search;

import java.util.List;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.data.CreateDirectory;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.CreateSearchIndex;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateWorksheet;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.service.Entity;

/**
 * Creators for the Explore entity types only {@link ExploreAsset} needs: charts, data models,
 * search indexes, drive assets and knowledge pages. Kept apart from {@link SearchAssetFixtures},
 * which holds the assets and queries every search IT shares.
 */
final class ExploreAssetCreators {

  private static final String DESCRIPTION = "Explore asset fixture";

  private ExploreAssetCreators() {}

  static EntityInterface<?> createChart(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .charts()
        .create(
            new CreateChart()
                .withName(ns.prefix("chart"))
                .withChartType(ChartType.Other)
                .withService(
                    DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createDashboardDataModel(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .dashboardDataModels()
        .create(
            new CreateDashboardDataModel()
                .withName(ns.prefix("datamodel"))
                .withDataModelType(DataModelType.MetabaseDataModel)
                .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                .withService(
                    DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createSearchIndex(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .searchIndexes()
        .create(
            new CreateSearchIndex()
                .withName(ns.prefix("searchindex"))
                .withFields(
                    List.of(
                        new SearchIndexField()
                            .withName("id")
                            .withDataType(SearchIndexDataType.KEYWORD)))
                .withService(
                    SearchServiceTestFactory.createElasticSearch(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createDirectory(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .directories()
        .create(
            new CreateDirectory().withName(ns.prefix("directory")).withService(driveService(ns)));
  }

  static EntityInterface<?> createFile(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .files()
        .create(new CreateFile().withName(ns.prefix("file")).withService(driveService(ns)));
  }

  static EntityInterface<?> createSpreadsheet(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .spreadsheets()
        .create(
            new CreateSpreadsheet()
                .withName(ns.prefix("spreadsheet"))
                .withService(driveService(ns)));
  }

  static EntityInterface<?> createWorksheet(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .worksheets()
        .create(
            new CreateWorksheet()
                .withName(ns.prefix("worksheet"))
                .withSpreadsheet(createSpreadsheet(ns).getFullyQualifiedName()));
  }

  private static String driveService(TestNamespace ns) {
    return ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns))
        .getFullyQualifiedName();
  }

  static EntityInterface<?> createPage(TestNamespace ns) {
    return ns.trackRoot(
        Entity.PAGE,
        SearchAssetFixtures.client()
            .pages()
            .create(
                new CreatePage()
                    .withName(ns.prefix(SearchAssetFixtures.uniqueName("page")))
                    .withPageType(PageType.ARTICLE)
                    .withPage(new Article())
                    .withDescription(DESCRIPTION)));
  }
}
