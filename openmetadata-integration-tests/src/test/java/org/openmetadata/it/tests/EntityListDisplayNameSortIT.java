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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.util.UriTestUtils.assertHttpStatus;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDirectory;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * {@code sortBy=displayName} on the entity list endpoints: the order is the label shown (display
 * name, falling back to name when blank), case-insensitive, ties broken by id, read from the
 * database and paged with sort-aware cursors. Fixtures are seeded so that ascending {@code name} is
 * the reverse of ascending label, so a listing that ignored the sort fails.
 * ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class EntityListDisplayNameSortIT {

  private static Table createTable(DatabaseSchema schema, String name, String displayName) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDisplayName(displayName)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  private static ListParams sortedTables(DatabaseSchema schema, String sortOrder, int limit) {
    return new ListParams()
        .setLimit(limit)
        .addQueryParam("databaseSchema", schema.getFullyQualifiedName())
        .addQueryParam("sortBy", "displayName")
        .addQueryParam("sortOrder", sortOrder);
  }

  private static ListResponse<Table> listTables(ListParams params) {
    return SdkClients.adminClient().tables().list(params);
  }

  private static List<String> labels(ListResponse<Table> page) {
    return page.getData().stream()
        .map(table -> table.getDisplayName() == null ? table.getName() : table.getDisplayName())
        .toList();
  }

  /** Walks every page forward and returns the labels in the order they were served. */
  private static List<String> walkForward(DatabaseSchema schema, String sortOrder, int limit) {
    List<String> walked = new ArrayList<>();
    String after = null;
    int pages = 0;
    do {
      ListParams params = sortedTables(schema, sortOrder, limit);
      if (after != null) {
        params.setAfter(after);
      }
      ListResponse<Table> page = listTables(params);
      walked.addAll(labels(page));
      after = page.getPaging().getAfter();
      pages++;
    } while (after != null && pages < 50);
    assertNull(after, "keyset walk did not terminate");
    return walked;
  }

  @Test
  void ordersByTheLabelShown_ascendingAndDescending(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    String banana = "Banana " + ns.prefix("t");
    String cherry = "cherry " + ns.prefix("t");
    createTable(schema, ns.prefix("a_table"), cherry);
    createTable(schema, ns.prefix("b_table"), banana);
    // No display name: ordered by its name, which sorts first.
    String apple = ns.prefix("Apple");
    createTable(schema, apple, null);

    assertEquals(
        List.of(apple, banana, cherry), labels(listTables(sortedTables(schema, "asc", 50))));
    assertEquals(
        List.of(cherry, banana, apple), labels(listTables(sortedTables(schema, "desc", 50))));
  }

  @Test
  void pagesForwardAndBackWithoutGapsOrDuplicates(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      String label = "label-" + i + "-" + ns.prefix("t");
      expected.add(label);
      createTable(schema, ns.prefix("z" + (9 - i)), label);
    }

    assertEquals(expected, walkForward(schema, "asc", 2));
    assertEquals(expected.reversed(), walkForward(schema, "desc", 2));

    ListResponse<Table> first = listTables(sortedTables(schema, "asc", 2));
    ListResponse<Table> second =
        listTables(sortedTables(schema, "asc", 2).setAfter(first.getPaging().getAfter()));
    assertEquals(expected.subList(2, 4), labels(second));
    assertEquals(5, second.getPaging().getTotal());

    ListResponse<Table> backToFirst =
        listTables(sortedTables(schema, "asc", 2).setBefore(second.getPaging().getBefore()));
    assertEquals(expected.subList(0, 2), labels(backToFirst));
    assertNull(backToFirst.getPaging().getBefore());
  }

  /** Labels differing only in case share one sort key, so only the id keeps the order total. */
  @Test
  void pagesThroughLabelsThatDifferOnlyInCase(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    String shared = "-" + ns.prefix("case");
    List<String> variants = List.of("aa" + shared, "AA" + shared, "Aa" + shared);
    for (int i = 0; i < variants.size(); i++) {
      createTable(schema, ns.prefix("t" + i), variants.get(i));
    }

    List<String> walked = walkForward(schema, "asc", 1);

    assertEquals(variants.size(), walked.size(), "keyset walk skipped or repeated a row");
    assertEquals(Set.copyOf(variants), Set.copyOf(walked));
  }

  /**
   * A display name has no character pattern, so an ingested title may hold a line break. A page that
   * ends or starts on it must still hand out a cursor the next request can read.
   */
  @Test
  void pagesAcrossALabelWithALineBreak(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<String> expected =
        List.of(
            "a " + ns.prefix("t"), "b line one\nline two " + ns.prefix("t"), "c " + ns.prefix("t"));
    for (int i = 0; i < expected.size(); i++) {
      createTable(schema, ns.prefix("z" + (9 - i)), expected.get(i));
    }

    assertEquals(expected, walkForward(schema, "asc", 1));

    ListResponse<Table> first = listTables(sortedTables(schema, "asc", 1));
    ListResponse<Table> middle =
        listTables(sortedTables(schema, "asc", 1).setAfter(first.getPaging().getAfter()));
    assertEquals(expected.subList(1, 2), labels(middle));
    ListResponse<Table> backToFirst =
        listTables(sortedTables(schema, "asc", 1).setBefore(middle.getPaging().getBefore()));
    assertEquals(expected.subList(0, 1), labels(backToFirst));
  }

  /**
   * A display name of only spaces is blank, so the row sorts by its name. MySQL's PAD SPACE
   * collation and PostgreSQL disagree on whether it equals '', so a page ending on it must still
   * hand out a cursor that resumes after it on both engines rather than restarting the list.
   */
  @Test
  void pagesPastADisplayNameOfOnlySpaces(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    createTable(schema, ns.prefix("z1"), "a " + ns.prefix("t"));
    createTable(schema, "b" + ns.prefix("t"), "   ");
    createTable(schema, ns.prefix("z3"), "c " + ns.prefix("t"));
    List<String> expected = List.of("a " + ns.prefix("t"), "   ", "c " + ns.prefix("t"));

    assertEquals(expected, walkForward(schema, "asc", 1));
    assertEquals(expected.reversed(), walkForward(schema, "desc", 1));

    ListResponse<Table> first = listTables(sortedTables(schema, "asc", 1));
    ListResponse<Table> middle =
        listTables(sortedTables(schema, "asc", 1).setAfter(first.getPaging().getAfter()));
    ListResponse<Table> last =
        listTables(sortedTables(schema, "asc", 1).setAfter(middle.getPaging().getAfter()));
    ListResponse<Table> backToMiddle =
        listTables(sortedTables(schema, "asc", 1).setBefore(last.getPaging().getBefore()));
    assertEquals(expected.subList(1, 2), labels(backToMiddle));
    ListResponse<Table> backToFirst =
        listTables(sortedTables(schema, "asc", 1).setBefore(backToMiddle.getPaging().getBefore()));
    assertEquals(expected.subList(0, 1), labels(backToFirst));
  }

  /** The key keeps 256 characters, so long labels sharing that prefix tie and page by id. */
  @Test
  void pagesThroughLabelsLongerThanTheSortKey(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    String prefix = "x".repeat(300);
    List<String> longLabels =
        List.of(prefix + "-a-" + ns.prefix("t"), prefix + "-b-" + ns.prefix("t"));
    createTable(schema, ns.prefix("t0"), longLabels.get(0));
    createTable(schema, ns.prefix("t1"), longLabels.get(1));
    createTable(schema, ns.prefix("t2"), "aaa-" + ns.prefix("t"));

    List<String> walked = walkForward(schema, "asc", 1);

    assertEquals("aaa-" + ns.prefix("t"), walked.getFirst());
    assertEquals(Set.copyOf(longLabels), Set.copyOf(walked.subList(1, 3)));
  }

  /**
   * Root-only listings narrow the rows with their own predicate (containers by FQN depth, drive
   * assets by the absence of a parent CONTAINS edge). Their names run opposite to their labels and
   * one nested row carries the lowest label, so a sorted page that dropped the root predicate or the
   * sort, or a cursor that disagreed with the order, fails here.
   */
  @Test
  void rootContainersSortByLabelAndPage(TestNamespace ns) {
    StorageService service = StorageServiceTestFactory.createS3(ns);
    List<String> labels = rootLabels(ns);
    Container first = null;
    for (int i = 0; i < labels.size(); i++) {
      Container root =
          SdkClients.adminClient()
              .containers()
              .create(
                  new CreateContainer()
                      .withName(ns.prefix("c" + (labels.size() - i)))
                      .withDisplayName(labels.get(i))
                      .withService(service.getFullyQualifiedName()));
      first = first == null ? root : first;
    }
    SdkClients.adminClient()
        .containers()
        .create(
            new CreateContainer()
                .withName(ns.prefix("nested"))
                .withDisplayName(NESTED_LABEL)
                .withService(service.getFullyQualifiedName())
                .withParent(first.getEntityReference()));

    assertRootWalk(
        labels,
        params -> SdkClients.adminClient().containers().list(rootParams(service.getName(), params)),
        Container::getDisplayName);
  }

  @Test
  void rootDirectoriesSortByLabelAndPage(TestNamespace ns) {
    DriveService service = DriveServiceTestFactory.createGoogleDrive(ns);
    List<String> labels = rootLabels(ns);
    Directory first = null;
    for (int i = 0; i < labels.size(); i++) {
      Directory root =
          SdkClients.adminClient()
              .directories()
              .create(
                  new CreateDirectory()
                      .withName(ns.prefix("d" + (labels.size() - i)))
                      .withDisplayName(labels.get(i))
                      .withService(service.getFullyQualifiedName()));
      first = first == null ? root : first;
    }
    SdkClients.adminClient()
        .directories()
        .create(
            new CreateDirectory()
                .withName(ns.prefix("nested"))
                .withDisplayName(NESTED_LABEL)
                .withService(service.getFullyQualifiedName())
                .withParent(first.getFullyQualifiedName()));

    assertRootWalk(
        labels,
        params ->
            SdkClients.adminClient().directories().list(rootParams(service.getName(), params)),
        Directory::getDisplayName);
  }

  @Test
  void rootFilesAndSpreadsheetsSortByLabelAndPage(TestNamespace ns) {
    DriveService service = DriveServiceTestFactory.createGoogleDrive(ns);
    Directory folder =
        SdkClients.adminClient()
            .directories()
            .create(
                new CreateDirectory()
                    .withName(ns.prefix("folder"))
                    .withService(service.getFullyQualifiedName()));
    List<String> labels = rootLabels(ns);
    for (int i = 0; i < labels.size(); i++) {
      SdkClients.adminClient()
          .files()
          .create(
              new CreateFile()
                  .withName(ns.prefix("f" + (labels.size() - i)))
                  .withDisplayName(labels.get(i))
                  .withService(service.getFullyQualifiedName()));
      SdkClients.adminClient()
          .spreadsheets()
          .create(
              new CreateSpreadsheet()
                  .withName(ns.prefix("s" + (labels.size() - i)))
                  .withDisplayName(labels.get(i))
                  .withService(service.getFullyQualifiedName()));
    }
    SdkClients.adminClient()
        .files()
        .create(
            new CreateFile()
                .withName(ns.prefix("nested_file"))
                .withDisplayName(NESTED_LABEL)
                .withService(service.getFullyQualifiedName())
                .withDirectory(folder.getFullyQualifiedName()));
    SdkClients.adminClient()
        .spreadsheets()
        .create(
            new CreateSpreadsheet()
                .withName(ns.prefix("nested_sheet"))
                .withDisplayName(NESTED_LABEL)
                .withService(service.getFullyQualifiedName())
                .withParent(folder.getEntityReference()));

    assertRootWalk(
        labels,
        params -> SdkClients.adminClient().files().list(rootParams(service.getName(), params)),
        File::getDisplayName);
    assertRootWalk(
        labels,
        params ->
            SdkClients.adminClient().spreadsheets().list(rootParams(service.getName(), params)),
        Spreadsheet::getDisplayName);
  }

  private static final String NESTED_LABEL = "0 nested";

  /** Labels in ascending order; each fixture gives them names in the opposite order. */
  private static List<String> rootLabels(TestNamespace ns) {
    return List.of("aa " + ns.prefix("r"), "Mm " + ns.prefix("r"), "zz " + ns.prefix("r"));
  }

  private static ListParams rootParams(String service, ListParams page) {
    return page.setService(service).addQueryParam("root", "true");
  }

  /**
   * Pages one row at a time forward in ascending order, back again from the last page, and once
   * in descending order, checking the labels and the root-only total each way.
   */
  private static <T> void assertRootWalk(
      List<String> labels, Function<ListParams, ListResponse<T>> list, Function<T, String> label) {
    List<String> forward = new ArrayList<>();
    ListResponse<T> page = list.apply(sortedPage("asc", null, null));
    forward.addAll(page.getData().stream().map(label).toList());
    assertEquals(labels.size(), page.getPaging().getTotal());
    while (page.getPaging().getAfter() != null) {
      page = list.apply(sortedPage("asc", page.getPaging().getAfter(), null));
      forward.addAll(page.getData().stream().map(label).toList());
    }
    assertEquals(labels, forward);

    List<String> backward = new ArrayList<>(page.getData().stream().map(label).toList());
    while (page.getPaging().getBefore() != null) {
      page = list.apply(sortedPage("asc", null, page.getPaging().getBefore()));
      backward.addAll(0, page.getData().stream().map(label).toList());
    }
    assertEquals(labels, backward);

    ListResponse<T> descending = list.apply(sortedPage("desc", null, null).setLimit(50));
    assertEquals(labels.reversed(), descending.getData().stream().map(label).toList());
  }

  private static ListParams sortedPage(String sortOrder, String after, String before) {
    ListParams params =
        new ListParams()
            .setLimit(1)
            .addQueryParam("sortBy", "displayName")
            .addQueryParam("sortOrder", sortOrder);
    if (after != null) {
      params.setAfter(after);
    }
    if (before != null) {
      params.setBefore(before);
    }
    return params;
  }

  @Test
  void rejectsAnUnsupportedSortFieldOrOrder(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    String base = "/v1/tables?databaseSchema=" + encodeURIComponent(schema.getFullyQualifiedName());

    assertHttpStatus(400, HttpMethod.GET, base + "&sortBy=description", null);
    assertHttpStatus(400, HttpMethod.GET, base + "&sortBy=displayName&sortOrder=sideways", null);
    assertHttpStatus(
        400, HttpMethod.GET, base + "&sortBy=displayName&includeEmptyTestSuite=false", null);
  }

  @Test
  void withoutSortByTheListStaysOrderedByName(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    createTable(schema, ns.prefix("a_table"), "zzz " + ns.prefix("t"));
    createTable(schema, ns.prefix("b_table"), "aaa " + ns.prefix("t"));

    ListResponse<Table> page =
        listTables(
            new ListParams()
                .setLimit(50)
                .addQueryParam("databaseSchema", schema.getFullyQualifiedName()));

    assertEquals(
        List.of(ns.prefix("a_table"), ns.prefix("b_table")),
        page.getData().stream().map(Table::getName).toList());
    assertNotNull(page.getPaging());
  }
}
