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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createDomain;
import static org.openmetadata.it.tests.NearestInheritedFixtures.ids;
import static org.openmetadata.it.tests.NearestInheritedFixtures.refIds;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.DOMAINS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.OWNERS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.assertEntryStays;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.awaitEntry;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * An entity with no owner or domain of its own takes the one of its nearest ancestor that has one,
 * and only where its type inherits that field. A change further up the tree must reach, in search,
 * only the entries that inherit it through the changed entity, so that each entry says what the API
 * says. This class covers glossaries
 * and their terms, classifications and their tags, and dashboards and their charts.
 */
@ExtendWith(TestNamespaceExtension.class)
public class NearestInheritedGlossaryTagAndDashboardValuePropagationIT {
  @Test
  void dashboardServiceDomainsPropagateWithoutOwners(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DashboardService service = DashboardServiceTestFactory.createMetabase(ns);
    final String serviceId = service.getId().toString();
    final Dashboard dashboard =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(ns.shortPrefix("dashboard"))
                    .withService(service.getFullyQualifiedName()));
    final Domain domain = createDomain(client, ns, "dashboard_domain");
    final DashboardService current = client.dashboardServices().get(serviceId, "owners,domains");
    client
        .dashboardServices()
        .update(
            serviceId,
            current
                .withOwners(List.of(SharedEntities.get().USER1_REF))
                .withDomains(List.of(domain.getEntityReference())));

    final Dashboard response =
        client.dashboards().get(dashboard.getId().toString(), "owners,domains");
    assertEquals(List.of(), refIds(response.getOwners()));
    assertEquals(ids(domain), refIds(response.getDomains()));
    awaitEntry(Entity.DASHBOARD, dashboard.getId(), DOMAINS, ids(domain));
    assertEntryStays(Entity.DASHBOARD, dashboard.getId(), OWNERS, List.of());
  }

  @Test
  void aGlossaryOwnerReachesNestedTermsThroughTheirParent(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            client
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("glossary"))
                        .withDescription("Terms")));
    final EntityReference glossaryOwner = SharedEntities.get().USER1_REF;
    final EntityReference termOwner = SharedEntities.get().USER2_REF;
    final GlossaryTerm assigned =
        createTerm(client, glossary, "assigned", null, List.of(termOwner));
    final GlossaryTerm open = createTerm(client, glossary, "open", null, List.of());
    final GlossaryTerm protectedTerm =
        createTerm(client, glossary, "assigned_child", assigned, List.of());
    final GlossaryTerm inheritingTerm = createTerm(client, glossary, "open_child", open, List.of());
    final String glossaryId = glossary.getId().toString();
    client
        .glossaries()
        .update(
            glossaryId,
            client.glossaries().get(glossaryId, OWNERS).withOwners(List.of(glossaryOwner)));

    assertEquals(ids(glossaryOwner), apiTermOwners(client, inheritingTerm));
    assertEquals(ids(termOwner), apiTermOwners(client, protectedTerm));
    awaitEntry(Entity.GLOSSARY_TERM, inheritingTerm.getId(), OWNERS, ids(glossaryOwner));
    assertEntryStays(Entity.GLOSSARY_TERM, protectedTerm.getId(), OWNERS, ids(termOwner));

    final String termId = assigned.getId().toString();
    client
        .glossaryTerms()
        .update(termId, client.glossaryTerms().get(termId, OWNERS).withOwners(List.of()));
    assertEquals(ids(glossaryOwner), apiTermOwners(client, protectedTerm));
    awaitEntry(Entity.GLOSSARY_TERM, protectedTerm.getId(), OWNERS, ids(glossaryOwner));
  }

  @Test
  void nestedTagsInheritOwnersFromTheirClassification(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference tagOwner = SharedEntities.get().USER2_REF;
    final EntityReference classificationOwner = SharedEntities.get().USER1_REF;
    final Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION,
            client
                .classifications()
                .create(
                    new CreateClassification()
                        .withName(ns.shortPrefix("classification"))
                        .withDescription("Classification")));
    final Tag parent =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("parent")
                    .withDescription("Parent")
                    .withClassification(classification.getFullyQualifiedName())
                    .withOwners(List.of(tagOwner)));
    final Tag child =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("child")
                    .withDescription("Child")
                    .withClassification(classification.getFullyQualifiedName())
                    .withParent(parent.getFullyQualifiedName()));
    final String classificationId = classification.getId().toString();
    client
        .classifications()
        .update(
            classificationId,
            client
                .classifications()
                .get(classificationId, OWNERS)
                .withOwners(List.of(classificationOwner)));

    assertEquals(
        ids(classificationOwner),
        refIds(client.tags().get(child.getId().toString(), OWNERS).getOwners()));
    awaitEntry(Entity.TAG, child.getId(), OWNERS, ids(classificationOwner));
    assertEntryStays(Entity.TAG, parent.getId(), OWNERS, ids(tagOwner));
  }

  @Test
  void aDashboardOwnerAndDomainStayOffItsCharts(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference dashboardOwner = SharedEntities.get().USER1_REF;
    final DashboardService service = DashboardServiceTestFactory.createMetabase(ns);
    final Chart chart =
        client
            .charts()
            .create(
                new CreateChart()
                    .withName(ns.shortPrefix("chart"))
                    .withService(service.getFullyQualifiedName())
                    .withChartType(ChartType.Bar));
    final Dashboard dashboard =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(ns.shortPrefix("dashboard"))
                    .withService(service.getFullyQualifiedName())
                    .withCharts(List.of(chart.getFullyQualifiedName())));
    final Domain domain = createDomain(client, ns, "dashboard_only_domain");
    final Dashboard current =
        client.dashboards().get(dashboard.getId().toString(), "owners,domains");
    client
        .dashboards()
        .update(
            dashboard.getId().toString(),
            current
                .withOwners(List.of(dashboardOwner))
                .withDomains(List.of(domain.getEntityReference())));

    final Chart response = client.charts().get(chart.getId().toString(), "owners,domains");
    assertEquals(List.of(), refIds(response.getOwners()));
    assertEquals(List.of(), refIds(response.getDomains()));
    awaitEntry(Entity.DASHBOARD, dashboard.getId(), OWNERS, ids(dashboardOwner));
    awaitEntry(Entity.DASHBOARD, dashboard.getId(), DOMAINS, ids(domain));
    assertEntryStays(Entity.CHART, chart.getId(), OWNERS, List.of());
    assertEntryStays(Entity.CHART, chart.getId(), DOMAINS, List.of());
  }

  private static GlossaryTerm createTerm(
      final OpenMetadataClient client,
      final Glossary glossary,
      final String name,
      final GlossaryTerm parent,
      final List<EntityReference> owners) {
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription("Term")
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent == null ? null : parent.getFullyQualifiedName())
                .withOwners(owners));
  }

  private static List<String> apiTermOwners(
      final OpenMetadataClient client, final GlossaryTerm term) {
    return refIds(client.glossaryTerms().get(term.getId().toString(), OWNERS).getOwners());
  }
}
