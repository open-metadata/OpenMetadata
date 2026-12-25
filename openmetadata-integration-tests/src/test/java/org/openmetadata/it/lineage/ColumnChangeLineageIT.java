package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** What an edge's column mappings hold after a column of an asset that is not a table changes. */
@ExtendWith(TestNamespaceExtension.class)
class ColumnChangeLineageIT {

  @Test
  void renamedDataModelColumn_isRenamedInItsLineage(final TestNamespace ns) {
    final DashboardDataModel dataModel = dataModel(ns, "amount", ColumnDataType.INT);
    final Table table = table(ns);
    mapColumn(table, dataModel, "amount");

    putColumn(ns, dataModel, "AMOUNT", ColumnDataType.INT);

    assertEquals(
        List.of(dataModel.getFullyQualifiedName() + ".AMOUNT"), mappedColumns(table, dataModel));
  }

  @Test
  void dataModelColumnWhoseTypeChanged_keepsItsLineage(final TestNamespace ns) {
    final DashboardDataModel dataModel = dataModel(ns, "amount", ColumnDataType.INT);
    final Table table = table(ns);
    mapColumn(table, dataModel, "amount");

    putColumn(ns, dataModel, "amount", ColumnDataType.BIGINT);

    assertEquals(
        List.of(dataModel.getFullyQualifiedName() + ".amount"), mappedColumns(table, dataModel));
  }

  private static Table table(final TestNamespace ns) {
    return TableTestFactory.createWithName(
        ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName(), "source");
  }

  private static DashboardDataModel dataModel(
      final TestNamespace ns, final String column, final ColumnDataType type) {
    final String service = DashboardServiceTestFactory.createLooker(ns).getFullyQualifiedName();
    return SdkClients.adminClient()
        .dashboardDataModels()
        .create(createRequest(ns, service, column, type));
  }

  private static void putColumn(
      final TestNamespace ns,
      final DashboardDataModel dataModel,
      final String column,
      final ColumnDataType type) {
    final String service = dataModel.getService().getFullyQualifiedName();
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dashboard/datamodels",
            createRequest(ns, service, column, type),
            DashboardDataModel.class);
  }

  private static CreateDashboardDataModel createRequest(
      final TestNamespace ns,
      final String service,
      final String column,
      final ColumnDataType type) {
    return new CreateDashboardDataModel()
        .withName(ns.prefix("model"))
        .withService(service)
        .withDataModelType(DataModelType.LookMlView)
        .withColumns(List.of(new Column().withName(column).withDataType(type)));
  }

  private static void mapColumn(
      final Table table, final DashboardDataModel dataModel, final String column) {
    final ColumnLineage mapping =
        new ColumnLineage()
            .withFromColumns(List.of(table.getColumns().getFirst().getFullyQualifiedName()))
            .withToColumn(dataModel.getFullyQualifiedName() + "." + column);
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(
                            new EntityReference().withId(table.getId()).withType(Entity.TABLE))
                        .withToEntity(
                            new EntityReference()
                                .withId(dataModel.getId())
                                .withType(Entity.DASHBOARD_DATA_MODEL))
                        .withLineageDetails(
                            new LineageDetails().withColumnsLineage(List.of(mapping)))));
  }

  private static List<String> mappedColumns(final Table table, final DashboardDataModel dataModel) {
    final String edge =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/lineage/getLineageEdge/" + table.getId() + "/" + dataModel.getId(),
                null);
    return JsonUtils.treeToValue(JsonUtils.readTree(edge).get("edge"), LineageDetails.class)
        .getColumnsLineage()
        .stream()
        .map(ColumnLineage::getToColumn)
        .toList();
  }
}
