/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.lineage;

import static org.openmetadata.service.Entity.CHART;
import static org.openmetadata.service.Entity.DASHBOARD;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.LineageRepository;

/**
 * Keeps one Dashboard to Chart lineage edge for every chart a dashboard holds. The edges carry
 * their own source, so an {@code overrideLineage} run, which deletes the {@code DashboardLineage}
 * edges into a chart, leaves them in place. An edge between the two written by anyone else is
 * never replaced or removed. ADR:2026-12-04-the-server-owns-dashboard-to-chart-lineage
 */
@Slf4j
public final class DashboardChartLineageSync {
  private static final LineageDetails.Source SOURCE = LineageDetails.Source.DASHBOARD_CHART_LINEAGE;

  private final LineageRepository lineageRepository;
  private final EntityRelationshipDAO relationshipDAO;

  public DashboardChartLineageSync(
      final LineageRepository lineageRepository, final EntityRelationshipDAO relationshipDAO) {
    this.lineageRepository = lineageRepository;
    this.relationshipDAO = relationshipDAO;
  }

  /** Reads each dashboard's charts from the database, so a partial entity cannot drop edges. */
  public void sync(final List<Dashboard> dashboards) {
    dashboards.forEach(this::syncDashboard);
  }

  // Runs after the dashboard committed, as a post-commit action that only logs: any failure here
  // is caught per dashboard so the rest of a bulk write still gets its edges.
  private void syncDashboard(final Dashboard dashboard) {
    try {
      addMissingEdges(dashboard);
      removeStaleEdges(dashboard);
    } catch (RuntimeException exception) {
      LOG.warn("Could not sync the chart lineage of dashboard {}", dashboard.getId(), exception);
    }
  }

  private void addMissingEdges(final Dashboard dashboard) {
    final Map<UUID, LineageDetails.Source> edgeSources = chartEdgeSources(dashboard.getId());
    heldChartIds(dashboard.getId()).stream()
        .filter(chartId -> !edgeSources.containsKey(chartId))
        .forEach(chartId -> addEdge(dashboard, chartId));
  }

  // Reads the charts again after adding: a save that committed meanwhile may have dropped a chart
  // whose edge was just added, and its own sync may already have finished.
  private void removeStaleEdges(final Dashboard dashboard) {
    final Set<UUID> heldCharts = heldChartIds(dashboard.getId());
    chartEdgeSources(dashboard.getId()).entrySet().stream()
        .filter(edge -> edge.getValue() == SOURCE && !heldCharts.contains(edge.getKey()))
        .forEach(edge -> removeEdge(dashboard, edge.getKey()));
  }

  private Set<UUID> heldChartIds(final UUID dashboardId) {
    return relationshipDAO
        .findTo(dashboardId, DASHBOARD, Relationship.HAS.ordinal(), CHART)
        .stream()
        .map(EntityRelationshipRecord::getId)
        .collect(Collectors.toSet());
  }

  private Map<UUID, LineageDetails.Source> chartEdgeSources(final UUID dashboardId) {
    final Map<UUID, LineageDetails.Source> sources = new HashMap<>();
    for (final EntityRelationshipRecord edge :
        relationshipDAO.findTo(dashboardId, DASHBOARD, Relationship.UPSTREAM.ordinal(), CHART)) {
      sources.put(edge.getId(), sourceOf(edge.getJson()));
    }
    return sources;
  }

  // A row without details was written by another writer; a null source keeps it out of our edges.
  private static LineageDetails.Source sourceOf(final String json) {
    final LineageDetails details = JsonUtils.readValue(json, LineageDetails.class);
    return details == null ? null : details.getSource();
  }

  private void addEdge(final Dashboard dashboard, final UUID chartId) {
    final EntitiesEdge edge =
        new EntitiesEdge()
            .withFromEntity(new EntityReference().withId(dashboard.getId()).withType(DASHBOARD))
            .withToEntity(new EntityReference().withId(chartId).withType(CHART))
            .withLineageDetails(new LineageDetails().withSource(SOURCE));
    try {
      lineageRepository.addLineage(new AddLineage().withEdge(edge), dashboard.getUpdatedBy());
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not add the lineage edge from dashboard {} to chart {}",
          dashboard.getId(),
          chartId,
          exception);
    }
  }

  private void removeEdge(final Dashboard dashboard, final UUID chartId) {
    try {
      lineageRepository.deleteLineage(
          DASHBOARD,
          dashboard.getId().toString(),
          CHART,
          chartId.toString(),
          dashboard.getUpdatedBy());
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not remove the lineage edge from dashboard {} to chart {}",
          dashboard.getId(),
          chartId,
          exception);
    }
  }
}
