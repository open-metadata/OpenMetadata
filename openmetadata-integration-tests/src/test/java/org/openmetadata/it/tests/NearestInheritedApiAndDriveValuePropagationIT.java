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
import static org.openmetadata.it.tests.NearestInheritedFixtures.createOwner;
import static org.openmetadata.it.tests.NearestInheritedFixtures.ids;
import static org.openmetadata.it.tests.NearestInheritedFixtures.refIds;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.DOMAINS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.OWNERS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.assertEntryStays;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.awaitEntry;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateDirectory;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateWorksheet;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.type.APIRequestMethod;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * An entity with no owner or domain of its own takes the one of its nearest ancestor that has one,
 * and only where its type inherits that field. A change further up the tree must reach, in search,
 * only the entries that inherit it through the changed entity, so that each entry says what the API
 * says. This class covers the API
 * service hierarchy (collections and endpoints) and the drive hierarchy (directories, files,
 * spreadsheets and worksheets).
 */
@ExtendWith(TestNamespaceExtension.class)
public class NearestInheritedApiAndDriveValuePropagationIT {
  @Test
  void apiEndpointsFollowTheDomainOfTheirCollection(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final ApiService service = APIServiceTestFactory.createRest(ns);
    final Domain nearer = createDomain(client, ns, "collection_domain");
    final Domain serviceDomain = createDomain(client, ns, "api_domain");
    final APICollection open = createCollection(client, ns, service, "open_collection", List.of());
    final APICollection assigned =
        createCollection(
            client, ns, service, "assigned_collection", List.of(nearer.getFullyQualifiedName()));
    final APIEndpoint openEndpoint = createEndpoint(client, ns, open);
    final APIEndpoint assignedEndpoint = createEndpoint(client, ns, assigned);
    final String serviceId = service.getId().toString();
    final ApiService current = client.apiServices().get(serviceId, "owners,domains");
    client
        .apiServices()
        .update(
            serviceId,
            current
                .withOwners(List.of(createOwner(ns, "ownera")))
                .withDomains(List.of(serviceDomain.getEntityReference())));

    final APIEndpoint openResponse =
        client.apiEndpoints().get(openEndpoint.getId().toString(), "owners,domains");
    final APIEndpoint assignedResponse =
        client.apiEndpoints().get(assignedEndpoint.getId().toString(), "owners,domains");
    assertEquals(List.of(), refIds(openResponse.getOwners()));
    assertEquals(ids(serviceDomain), refIds(openResponse.getDomains()));
    assertEquals(ids(nearer), refIds(assignedResponse.getDomains()));
    awaitEntry(Entity.API_ENDPOINT, openEndpoint.getId(), DOMAINS, ids(serviceDomain));
    assertEntryStays(Entity.API_ENDPOINT, assignedEndpoint.getId(), DOMAINS, ids(nearer));
    assertEntryStays(Entity.API_ENDPOINT, openEndpoint.getId(), OWNERS, List.of());
    assertEntryStays(Entity.API_COLLECTION, open.getId(), OWNERS, List.of());
  }

  @Test
  void aCollectionDomainSetRightAfterAServiceDomainIsTheOneEndpointsKeepInSearch(
      final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final ApiService service = APIServiceTestFactory.createRest(ns);
    final Domain serviceDomain = createDomain(client, ns, "api_race_domain");
    final Domain collectionDomain = createDomain(client, ns, "collection_race_domain");
    final APICollection collection =
        createCollection(client, ns, service, "race_collection", List.of());
    final List<APIEndpoint> endpoints =
        IntStream.range(0, 6)
            .mapToObj(index -> createEndpoint(client, ns, collection, "endpoint" + index))
            .toList();

    final String serviceId = service.getId().toString();
    client
        .apiServices()
        .update(
            serviceId,
            client
                .apiServices()
                .get(serviceId, DOMAINS)
                .withDomains(List.of(serviceDomain.getEntityReference())));
    final String collectionId = collection.getId().toString();
    client
        .apiCollections()
        .update(
            collectionId,
            client
                .apiCollections()
                .get(collectionId, DOMAINS)
                .withDomains(List.of(collectionDomain.getEntityReference())));

    for (final APIEndpoint endpoint : endpoints) {
      assertEquals(
          ids(collectionDomain),
          refIds(client.apiEndpoints().get(endpoint.getId().toString(), DOMAINS).getDomains()));
      awaitEntry(Entity.API_ENDPOINT, endpoint.getId(), DOMAINS, ids(collectionDomain));
    }
    for (final APIEndpoint endpoint : endpoints) {
      assertEntryStays(Entity.API_ENDPOINT, endpoint.getId(), DOMAINS, ids(collectionDomain));
    }

    client
        .apiCollections()
        .update(
            collectionId,
            client.apiCollections().get(collectionId, DOMAINS).withDomains(List.of()));
    for (final APIEndpoint endpoint : endpoints) {
      awaitEntry(Entity.API_ENDPOINT, endpoint.getId(), DOMAINS, ids(serviceDomain));
    }
  }

  private static APICollection createCollection(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final ApiService service,
      final String name,
      final List<String> domains) {
    return client
        .apiCollections()
        .create(
            new CreateAPICollection()
                .withName(ns.shortPrefix(name))
                .withService(service.getFullyQualifiedName())
                .withEndpointURL(URI.create("https://example.test/api"))
                .withDomains(domains));
  }

  private static APIEndpoint createEndpoint(
      final OpenMetadataClient client, final TestNamespace ns, final APICollection collection) {
    return createEndpoint(client, ns, collection, "endpoint");
  }

  private static APIEndpoint createEndpoint(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final APICollection collection,
      final String name) {
    return client
        .apiEndpoints()
        .create(
            new CreateAPIEndpoint()
                .withName(ns.shortPrefix(name))
                .withApiCollection(collection.getFullyQualifiedName())
                .withEndpointURL(URI.create("https://example.test/api/data"))
                .withRequestMethod(APIRequestMethod.GET));
  }

  @Test
  void aSpreadsheetDomainSetRightAfterAServiceDomainIsTheOneItsWorksheetsKeepInSearch(
      final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns, "drive"));
    final Domain serviceDomain = createDomain(client, ns, "drive_race_domain");
    final Domain spreadsheetDomain = createDomain(client, ns, "spreadsheet_race_domain");
    final Spreadsheet spreadsheet =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName("race")
                    .withService(service.getFullyQualifiedName()));
    final Worksheet worksheet =
        client
            .worksheets()
            .create(
                new CreateWorksheet()
                    .withName("worksheet")
                    .withSpreadsheet(spreadsheet.getFullyQualifiedName()));

    final String serviceId = service.getId().toString();
    client
        .driveServices()
        .update(
            serviceId,
            client
                .driveServices()
                .get(serviceId, DOMAINS)
                .withDomains(List.of(serviceDomain.getEntityReference())));
    final String spreadsheetId = spreadsheet.getId().toString();
    client
        .spreadsheets()
        .update(
            spreadsheetId,
            client
                .spreadsheets()
                .get(spreadsheetId, DOMAINS)
                .withDomains(List.of(spreadsheetDomain.getEntityReference())));

    assertEquals(ids(spreadsheetDomain), apiWorksheetDomains(client, worksheet));
    awaitEntry(Entity.WORKSHEET, worksheet.getId(), DOMAINS, ids(spreadsheetDomain));
    assertEntryStays(Entity.WORKSHEET, worksheet.getId(), DOMAINS, ids(spreadsheetDomain));
  }

  @Test
  void driveDescendantsKeepTheirNearestDomain(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns, "drive"));
    final Domain directoryDomain = createDomain(client, ns, "directory_domain");
    final Domain serviceDomain = createDomain(client, ns, "drive_domain");
    final Directory directory =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("root")
                    .withService(service.getFullyQualifiedName())
                    .withDomains(List.of(directoryDomain.getFullyQualifiedName())));
    final Directory nested =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("nested")
                    .withService(service.getFullyQualifiedName())
                    .withParent(directory.getFullyQualifiedName()));
    final File file =
        client
            .files()
            .create(
                new CreateFile()
                    .withName("file")
                    .withService(service.getFullyQualifiedName())
                    .withDirectory(nested.getFullyQualifiedName()));
    final Worksheet protectedSheet = createWorksheet(client, service, nested, "protected");
    final Worksheet openSheet = createWorksheet(client, service, null, "open");
    final String serviceId = service.getId().toString();
    client
        .driveServices()
        .update(
            serviceId,
            client
                .driveServices()
                .get(serviceId, "owners,domains")
                .withOwners(List.of(createOwner(ns, "ownera")))
                .withDomains(List.of(serviceDomain.getEntityReference())));

    assertEquals(ids(directoryDomain), apiWorksheetDomains(client, protectedSheet));
    assertEquals(ids(serviceDomain), apiWorksheetDomains(client, openSheet));
    awaitEntry(Entity.WORKSHEET, openSheet.getId(), DOMAINS, ids(serviceDomain));
    assertEntryStays(Entity.WORKSHEET, openSheet.getId(), OWNERS, List.of());
    assertEntryStays(Entity.WORKSHEET, protectedSheet.getId(), DOMAINS, ids(directoryDomain));
    assertEntryStays(Entity.FILE, file.getId(), DOMAINS, ids(directoryDomain));

    final String directoryId = directory.getId().toString();
    client
        .directories()
        .update(directoryId, client.directories().get(directoryId, DOMAINS).withDomains(List.of()));
    assertEquals(ids(serviceDomain), apiWorksheetDomains(client, protectedSheet));
    awaitEntry(Entity.WORKSHEET, protectedSheet.getId(), DOMAINS, ids(serviceDomain));
    awaitEntry(Entity.DIRECTORY, nested.getId(), DOMAINS, ids(serviceDomain));
    awaitEntry(Entity.FILE, file.getId(), DOMAINS, ids(serviceDomain));
  }

  @Test
  void aDeletedDirectoryTreeDoesNotKeepLiveDriveAssetsFromTheNewServiceDomain(
      final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns, "drive"));
    final Domain serviceDomain = createDomain(client, ns, "deleted_tree_domain");
    final Directory removed =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("removed")
                    .withService(service.getFullyQualifiedName()));
    client
        .directories()
        .create(
            new CreateDirectory()
                .withName("removed_child")
                .withService(service.getFullyQualifiedName())
                .withParent(removed.getFullyQualifiedName()));
    final Directory liveParent =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("live_parent")
                    .withService(service.getFullyQualifiedName()));
    final Directory liveChild =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("live_child")
                    .withService(service.getFullyQualifiedName())
                    .withParent(liveParent.getFullyQualifiedName()));
    final Spreadsheet live =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName("live")
                    .withService(service.getFullyQualifiedName())
                    .withParent(liveChild.getEntityReference()));
    client.directories().delete(removed.getId().toString(), Map.of("recursive", "true"));

    final String serviceId = service.getId().toString();
    client
        .driveServices()
        .update(
            serviceId,
            client
                .driveServices()
                .get(serviceId, DOMAINS)
                .withDomains(List.of(serviceDomain.getEntityReference())));

    awaitEntry(Entity.SPREADSHEET, live.getId(), DOMAINS, ids(serviceDomain));
    assertEquals(
        0,
        queuedRetries(serviceId, service.getFullyQualifiedName()),
        "the reconcile of the service finished without being sent to the retry queue");
  }

  @Test
  void aDeletedSpreadsheetKeepsTheDomainOfItsDeletedDirectoryAfterAServiceDomainChange(
      final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns, "drive"));
    final Domain directoryDomain = createDomain(client, ns, "deleted_dir_domain");
    final Domain serviceDomain = createDomain(client, ns, "deleted_dir_service_domain");
    final Directory directory =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("owned")
                    .withService(service.getFullyQualifiedName())
                    .withDomains(List.of(directoryDomain.getFullyQualifiedName())));
    final Spreadsheet spreadsheet =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName("removed_sheet")
                    .withService(service.getFullyQualifiedName())
                    .withParent(directory.getEntityReference()));
    final Spreadsheet atServiceRoot =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName("root_sheet")
                    .withService(service.getFullyQualifiedName()));
    client.directories().delete(directory.getId().toString(), Map.of("recursive", "true"));

    final String serviceId = service.getId().toString();
    client
        .driveServices()
        .update(
            serviceId,
            client
                .driveServices()
                .get(serviceId, DOMAINS)
                .withDomains(List.of(serviceDomain.getEntityReference())));

    awaitEntry(Entity.SPREADSHEET, atServiceRoot.getId(), DOMAINS, ids(serviceDomain));
    awaitEntry(Entity.DIRECTORY, directory.getId(), DOMAINS, ids(directoryDomain));
    assertEntryStays(Entity.SPREADSHEET, spreadsheet.getId(), DOMAINS, ids(directoryDomain));
  }

  /** The search retry rows of one entity; the queue API cannot filter by entity. */
  private static int queuedRetries(final String entityId, final String entityFqn) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM search_index_retry_queue "
                            + "WHERE entityId = :entityId AND entityFqn = :entityFqn")
                    .bind("entityId", entityId)
                    .bind("entityFqn", entityFqn)
                    .mapTo(Integer.class)
                    .one());
  }

  private static Worksheet createWorksheet(
      final OpenMetadataClient client,
      final DriveService service,
      final Directory directory,
      final String name) {
    final Spreadsheet spreadsheet =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName(name)
                    .withService(service.getFullyQualifiedName())
                    .withParent(directory == null ? null : directory.getEntityReference()));
    return client
        .worksheets()
        .create(
            new CreateWorksheet()
                .withName("worksheet")
                .withSpreadsheet(spreadsheet.getFullyQualifiedName()));
  }

  private static List<String> apiWorksheetDomains(
      final OpenMetadataClient client, final Worksheet worksheet) {
    return refIds(client.worksheets().get(worksheet.getId().toString(), DOMAINS).getDomains());
  }
}
