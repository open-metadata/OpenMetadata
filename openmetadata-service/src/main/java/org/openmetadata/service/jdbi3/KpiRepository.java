package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.DATA_INSIGHT_CHART;
import static org.openmetadata.service.Entity.DATA_INSIGHT_CUSTOM_CHART;
import static org.openmetadata.service.Entity.KPI;
import static org.openmetadata.service.Entity.getEntity;
import static org.openmetadata.service.Entity.getEntityByName;
import static org.quartz.DateBuilder.MILLISECONDS_IN_DAY;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResult;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.dataInsight.kpi.Kpi;
import org.openmetadata.schema.dataInsight.type.KpiResult;
import org.openmetadata.schema.dataInsight.type.KpiTarget;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO.OrderBy;
import org.openmetadata.service.resources.kpi.KpiResource;
import org.openmetadata.service.search.SearchGateway;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

@Slf4j
public class KpiRepository extends EntityRepository<Kpi> {
  private static final String KPI_RESULT_FIELD = "kpiResult";
  private static final String UPDATE_FIELDS =
      "targetValue,dataInsightChart,startDate,endDate,metricType";
  private static final String PATCH_FIELDS =
      "targetValue,dataInsightChart,description,startDate,endDate,metricType";

  public KpiRepository() {
    super(
        KpiResource.COLLECTION_PATH,
        KPI,
        Kpi.class,
        Entity.getCollectionDAO().kpiDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS);
  }

  @Override
  public void setFields(Kpi kpi, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    kpi.setDataInsightChart(
        fields.contains("dataInsightChart") ? getDataInsightChart(kpi) : kpi.getDataInsightChart());
    kpi.withKpiResult(
        fields.contains(KPI_RESULT_FIELD)
            ? getKpiResult(kpi.getFullyQualifiedName())
            : kpi.getKpiResult());
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<Kpi> kpis) {
    if (kpis == null || kpis.isEmpty()) {
      return;
    }

    if (fields.contains("dataInsightChart")) {
      fetchAndSetDataInsightCharts(kpis);
    }

    if (fields.contains(KPI_RESULT_FIELD)) {
      fetchAndSetKpiResults(kpis);
    }

    // Call parent implementation for other fields
    super.setFieldsInBulk(fields, kpis);
  }

  private void fetchAndSetDataInsightCharts(List<Kpi> kpis) {
    List<String> kpiIds = kpis.stream().map(Kpi::getId).map(UUID::toString).distinct().toList();

    // Bulk fetch data insight chart relationships
    List<CollectionDAO.EntityRelationshipObject> chartRecords =
        daoCollection
            .relationshipDAO()
            .findToBatch(kpiIds, Relationship.USES.ordinal(), KPI, DATA_INSIGHT_CUSTOM_CHART);

    // Create a map of KPI ID to chart reference
    Map<UUID, EntityReference> kpiToChartMap = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : chartRecords) {
      UUID kpiId = UUID.fromString(record.getFromId());
      EntityReference chartRef =
          Entity.getEntityReferenceById(
              DATA_INSIGHT_CUSTOM_CHART, UUID.fromString(record.getToId()), Include.ALL);
      kpiToChartMap.put(kpiId, chartRef);
    }

    // Set charts on KPIs
    for (Kpi kpi : kpis) {
      EntityReference chartRef = kpiToChartMap.get(kpi.getId());
      kpi.setDataInsightChart(chartRef);
    }
  }

  private void fetchAndSetKpiResults(List<Kpi> kpis) {
    // For KPI results, we need to fetch the latest data for each KPI
    // Since this involves search queries, we'll process them individually but in a more efficient
    // way
    long end = System.currentTimeMillis();
    long start = end - MILLISECONDS_IN_DAY;

    // Group KPIs by their data insight chart to potentially batch queries
    Map<UUID, List<Kpi>> chartToKpisMap = new HashMap<>();
    for (Kpi kpi : kpis) {
      if (kpi.getDataInsightChart() != null) {
        chartToKpisMap
            .computeIfAbsent(kpi.getDataInsightChart().getId(), k -> new ArrayList<>())
            .add(kpi);
      }
    }

    // Process each chart group
    for (Map.Entry<UUID, List<Kpi>> entry : chartToKpisMap.entrySet()) {
      try {
        DataInsightCustomChart chart =
            getEntity(DATA_INSIGHT_CUSTOM_CHART, entry.getKey(), null, Include.NON_DELETED);
        DataInsightCustomChartResultList resultList =
            searchRepository
                .getSearchGateway()
                .buildDIChart(
                    chart, start, end, false, AccessScope.system(SystemReason.KPI_EVALUATION));

        DataInsightCustomChartResult result = getMostRecentResult(resultList);
        if (result != null) {
          // Apply the result to all KPIs using this chart
          for (Kpi kpi : entry.getValue()) {
            KpiTarget target =
                new KpiTarget()
                    .withValue(result.getCount().toString())
                    .withTargetMet(result.getCount() >= kpi.getTargetValue());
            List<KpiTarget> targetList = new ArrayList<>();
            targetList.add(target);
            KpiResult kpiResult =
                new KpiResult()
                    .withKpiFqn(kpi.getFullyQualifiedName())
                    .withTimestamp(end)
                    .withTargetResult(targetList);
            kpi.withKpiResult(kpiResult);
          }
        }
      } catch (IOException | RuntimeException e) {
        // Log error but continue processing other KPIs
        LOG.warn("Failed to fetch KPI results for chart {}", entry.getKey(), e);
      }
    }
  }

  @Override
  public void clearFields(Kpi kpi, EntityUtil.Fields fields) {
    kpi.setDataInsightChart(fields.contains("dataInsightChart") ? kpi.getDataInsightChart() : null);
    kpi.withKpiResult(fields.contains(KPI_RESULT_FIELD) ? kpi.getKpiResult() : null);
  }

  @Override
  public void prepare(Kpi kpi, boolean update) {
    // validate targetDefinition
    DataInsightCustomChart chart =
        Entity.getEntity(kpi.getDataInsightChart(), null, Include.NON_DELETED);
    kpi.setDataInsightChart(chart.getEntityReference());
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("dataInsightChart", "kpiResult");
  }

  @Override
  public void storeEntity(Kpi kpi, boolean update) {
    store(kpi, update);
  }

  @Override
  public void storeEntities(List<Kpi> entities) {
    storeMany(entities);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Kpi> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Kpi::getId).toList();
    deleteFromMany(ids, Entity.KPI, Relationship.USES, Entity.DATA_INSIGHT_CUSTOM_CHART);
  }

  @Override
  public void storeRelationships(Kpi kpi) {
    // Add relationship from Kpi to dataInsightChart
    addRelationship(
        kpi.getId(),
        kpi.getDataInsightChart().getId(),
        KPI,
        DATA_INSIGHT_CUSTOM_CHART,
        Relationship.USES);
  }

  private EntityReference getDataInsightChart(Kpi kpi) {
    return getToEntityRef(kpi.getId(), Relationship.USES, DATA_INSIGHT_CUSTOM_CHART, true);
  }

  static DataInsightCustomChartResult getMostRecentResult(
      DataInsightCustomChartResultList resultList) {
    DataInsightCustomChartResult result = null;
    if (resultList != null && !nullOrEmpty(resultList.getResults())) {
      result = resultList.getResults().getLast();
    }
    return result;
  }

  public KpiResult getKpiResult(String fqn) {

    long end = System.currentTimeMillis();
    long start = end - MILLISECONDS_IN_DAY;

    Kpi kpi = getEntityByName(KPI, fqn, UPDATE_FIELDS, null);
    DataInsightCustomChart dataInsightCustomChart =
        getEntity(kpi.getDataInsightChart(), null, Include.NON_DELETED);
    DataInsightCustomChartResultList resultList;
    try {
      resultList =
          searchRepository
              .getSearchGateway()
              .buildDIChart(
                  dataInsightCustomChart,
                  start,
                  end,
                  false,
                  AccessScope.system(SystemReason.KPI_EVALUATION));
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
    DataInsightCustomChartResult result = getMostRecentResult(resultList);
    if (result != null) {
      KpiTarget target =
          new KpiTarget()
              .withValue(result.getCount().toString())
              .withTargetMet(result.getCount() >= kpi.getTargetValue());
      List<KpiTarget> targetList = new ArrayList<>();
      targetList.add(target);
      return new KpiResult()
          .withKpiFqn(kpi.getFullyQualifiedName())
          .withTimestamp(end)
          .withTargetResult(targetList);
    }
    return null;
  }

  /**
   * The KPI's chart over the whole catalog, as the scheduled evaluation computes it, so every caller
   * reads the same values. A caller whose search reads are filtered gets the rows without their
   * group and term labels, which can name assets the caller may not view
   * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
   */
  public DataInsightCustomChartResultList getKpiResults(
      String fqn, Long startTs, Long endTs, OrderBy orderBy, AccessScope caller)
      throws IOException {
    Kpi kpi = getEntityByName(KPI, fqn, UPDATE_FIELDS, null);
    DataInsightCustomChart dataInsightCustomChart =
        getEntity(kpi.getDataInsightChart(), null, Include.NON_DELETED);
    SearchGateway gateway = searchRepository.getSearchGateway();
    DataInsightCustomChartResultList results =
        gateway.buildDIChart(
            dataInsightCustomChart,
            startTs,
            endTs,
            false,
            AccessScope.system(SystemReason.KPI_EVALUATION));
    return gateway.filtersRows(caller) ? withoutLabels(results) : results;
  }

  static DataInsightCustomChartResultList withoutLabels(DataInsightCustomChartResultList results) {
    if (results != null) {
      listOrEmpty(results.getResults()).forEach(row -> row.withGroup(null).withTerm(null));
    }
    return results;
  }

  @Override
  public EntityRepository<Kpi>.EntityUpdater getUpdater(
      Kpi original, Kpi updated, Operation operation, ChangeSource changeSource) {
    return new KpiUpdater(original, updated, operation);
  }

  public class KpiUpdater extends EntityUpdater {
    public KpiUpdater(Kpi original, Kpi updated, Operation operation) {
      super(original, updated, operation);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(
          "dataInsightChart",
          () ->
              updateToRelationship(
                  "dataInsightChart",
                  KPI,
                  original.getId(),
                  Relationship.USES,
                  DATA_INSIGHT_CHART,
                  original.getDataInsightChart(),
                  updated.getDataInsightChart(),
                  false));
      compareAndUpdate(
          "targetValue",
          () ->
              recordChange(
                  "targetValue", original.getTargetValue(), updated.getTargetValue(), true));
      compareAndUpdate(
          "startDate",
          () -> recordChange("startDate", original.getStartDate(), updated.getStartDate()));
      compareAndUpdate(
          "endDate", () -> recordChange("endDate", original.getEndDate(), updated.getEndDate()));
      compareAndUpdate(
          "metricType",
          () -> recordChange("metricType", original.getMetricType(), updated.getMetricType()));
    }
  }
}
