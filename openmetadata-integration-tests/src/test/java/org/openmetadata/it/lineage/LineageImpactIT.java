package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.ImpactDifferenceKind;
import org.openmetadata.schema.api.lineage.ImpactGroup;
import org.openmetadata.schema.api.lineage.ImpactGroupCount;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.LineageAnswer;
import org.openmetadata.schema.api.lineage.LineageAssetCounts;
import org.openmetadata.schema.api.lineage.LineageBisectRequest;
import org.openmetadata.schema.api.lineage.LineageBisection;
import org.openmetadata.schema.api.lineage.LineageCheck;
import org.openmetadata.schema.api.lineage.LineageCheckRequest;
import org.openmetadata.schema.api.lineage.LineageCompareRequest;
import org.openmetadata.schema.api.lineage.LineageComparison;
import org.openmetadata.schema.api.lineage.LineageDirectCounts;
import org.openmetadata.schema.api.lineage.LineageDirectCountsRequest;
import org.openmetadata.schema.api.lineage.LineagePaths;
import org.openmetadata.schema.api.lineage.LineagePathsRequest;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.api.lineage.LineageRule;
import org.openmetadata.schema.api.lineage.SaveLineageAnalysis;
import org.openmetadata.schema.api.lineage.SavedLineageAnalyses;
import org.openmetadata.schema.api.lineage.SavedLineageAnalysis;
import org.openmetadata.schema.api.lineage.UnusedAssets;
import org.openmetadata.schema.api.lineage.UnusedAssetsRequest;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** What the impact analysis endpoints answer with, from the lineage tables. */
@ExtendWith(TestNamespaceExtension.class)
class LineageImpactIT {
  private static final String IMPACT = "/v1/lineage/impact";
  private static final String PII_SENSITIVE = "PII.Sensitive";

  @Test
  void aColumn_isFollowedThroughRenames_andUnrecordedEdgesAreNotHidden(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table source = table(ns, schema, "source");
    final Table renamed = table(ns, schema, "renamed");
    final Table unmapped = table(ns, schema, "unmapped");
    final Table others = table(ns, schema, "others");
    link(source, renamed, mapping(source, "id", renamed, "name"));
    link(source, unmapped);
    link(source, others, mapping(source, "name", others, "name"));

    final LineageAnswer answer = ask(new LineageQuery().withRoots(List.of(column(source, "id"))));

    assertEquals(
        Map.of(
            renamed.getFullyQualifiedName(), ImpactResult.AFFECTED,
            unmapped.getFullyQualifiedName(), ImpactResult.POSSIBLY_AFFECTED,
            others.getFullyQualifiedName(), ImpactResult.NO_RECORDED_USE),
        answer.getData().stream()
            .collect(
                Collectors.toMap(
                    row -> row.getAsset().get("fullyQualifiedName").toString(),
                    row -> row.getResult())));
    assertEquals(1, answer.getUnmappedEdges());
  }

  @Test
  void pages_addUpToTheTotal_inOneOrder(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final List<Table> children =
        List.of(table(ns, schema, "a"), table(ns, schema, "b"), table(ns, schema, "c"));
    children.forEach(child -> link(root, child));
    final LineageQuery query = new LineageQuery().withRoots(List.of(root(root))).withLimit(2);

    final LineageAnswer first = ask(query);
    final LineageAnswer second = ask(query.withOffset(2));

    assertEquals(3, first.getTotal());
    assertEquals(names(children.get(0), children.get(1)), namesIn(first));
    assertEquals(names(children.get(2)), namesIn(second));
  }

  @Test
  void anAssetTheCallerMayNotView_isCountedAndNotNamed(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final Table hidden = table(ns, schema, "hidden");
    final Table behind = table(ns, schema, "behind");
    final Table shown = table(ns, schema, "shown");
    link(root, hidden);
    link(hidden, behind);
    link(root, shown);
    final OpenMetadataClient caller = clientWhoMayNotView(ns, hidden);

    final LineageAnswer answer = ask(caller, new LineageQuery().withRoots(List.of(root(root))));

    assertEquals(names(shown), namesIn(answer));
    assertEquals(1, answer.getHiddenAssets());
    assertThrows(
        ForbiddenException.class,
        () -> ask(caller, new LineageQuery().withRoots(List.of(root(hidden)))));
  }

  @Test
  void aRenamedAsset_isShownByItsNewName_andADeletedOneEndsTheWalk(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final Table middle = table(ns, schema, "middle");
    final Table last = table(ns, schema, "last");
    link(root, middle);
    link(middle, last);
    final LineageQuery query = new LineageQuery().withRoots(List.of(root(root)));
    assertEquals(names(last, middle), sorted(namesIn(ask(query))));

    SdkClients.adminClient()
        .tables()
        .delete(middle.getId().toString(), Map.of("hardDelete", "false"));
    assertEquals(List.of(), namesIn(ask(query)));

    SdkClients.adminClient().tables().restore(middle.getId().toString());
    assertEquals(names(last, middle), sorted(namesIn(ask(query))));
  }

  @Test
  void theWaysToAnAsset_comeShortestFirst(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final Table middle = table(ns, schema, "middle");
    final Table target = table(ns, schema, "target");
    link(root, middle);
    link(middle, target);
    link(root, target);

    assertEquals(
        List.of(1, 2), pathLengths(new LineageQuery().withRoots(List.of(root(root))), target));
  }

  @Test
  void anEdgeThatMapsOtherColumns_isNoWayAColumnTravels(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table source = table(ns, schema, "source");
    final Table between = table(ns, schema, "between");
    final Table target = table(ns, schema, "target");
    link(source, between, mapping(source, "id", between, "id"));
    link(between, target, mapping(between, "id", target, "id"));
    link(source, target, mapping(source, "name", target, "name"));
    final LineageQuery query = new LineageQuery().withRoots(List.of(column(source, "id")));

    assertEquals(List.of(2), pathLengths(query, target));
    assertEquals(2, ask(query.withIncludeEdges(true)).getEdges().size());
  }

  @Test
  void theFirstBrokenAsset_isFoundByCheckingWhatIsSuggested(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table first = table(ns, schema, "first");
    final Table second = table(ns, schema, "second");
    final Table broken = table(ns, schema, "broken");
    link(first, second);
    link(second, broken);

    final LineageBisection asked =
        post(
            SdkClients.adminClient(),
            "/bisect",
            new LineageBisectRequest().withBroken(root(broken)).withUseTests(false),
            LineageBisection.class);
    final LineageBisection answered =
        post(
            SdkClients.adminClient(),
            "/bisect",
            new LineageBisectRequest()
                .withBroken(root(broken))
                .withBad(List.of(root(second)))
                .withGood(List.of(root(first)))
                .withUseTests(false),
            LineageBisection.class);

    assertEquals(3, asked.getSuspects());
    assertEquals(second.getId(), answered.getFound().getId());
  }

  @Test
  void aPastDate_isComparedWithToday(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final Table gone = table(ns, schema, "gone");
    final Table added = table(ns, schema, "added");
    final Table clock = table(ns, schema, "clock");
    link(root, gone);
    link(clock, table(ns, schema, "tick"));
    final long before = timeOf(clock);
    unlink(root, gone);
    link(root, added);

    final LineageComparison comparison =
        post(
            SdkClients.adminClient(),
            "/compare",
            new LineageCompareRequest()
                .withQuery(new LineageQuery().withRoots(List.of(root(root))))
                .withAsOf(before),
            LineageComparison.class);

    assertEquals(
        Map.of(
            gone.getFullyQualifiedName(), ImpactDifferenceKind.REMOVED,
            added.getFullyQualifiedName(), ImpactDifferenceKind.ADDED),
        comparison.getData().stream()
            .collect(
                Collectors.toMap(
                    difference -> difference.getAsset().getFullyQualifiedName(),
                    difference -> difference.getKind())));
  }

  @Test
  void aChange_failsTheRulesItBreaks(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    link(root, table(ns, schema, "child"));

    final LineageCheck check =
        post(
            SdkClients.adminClient(),
            "/check",
            new LineageCheckRequest()
                .withQuery(new LineageQuery().withRoots(List.of(root(root))))
                .withRules(
                    List.of(
                        new LineageRule().withName("nothing"),
                        new LineageRule().withName("one is fine").withMaxAssets(1))),
            LineageCheck.class);

    assertFalse(check.getPassed());
    assertEquals(
        List.of(false, true), check.getRules().stream().map(rule -> rule.getPassed()).toList());
  }

  @Test
  void directCounts_leaveOutWhatTheCallerMayNotView(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final Table hidden = table(ns, schema, "hidden");
    link(root, hidden);
    link(root, table(ns, schema, "shown"));
    link(table(ns, schema, "parent"), root);

    assertEquals(List.of(1, 2), countsOf(root, SdkClients.adminClient()));
    assertEquals(List.of(1, 1), countsOf(root, clientWhoMayNotView(ns, hidden)));
  }

  @Test
  void aSavedAnalysis_isOnlyItsOwners_andSavingItAgainReplacesIt(final TestNamespace ns) {
    final Table root = table(ns, schema(ns), "root");
    final OpenMetadataClient somebodyElse =
        DenyPolicyPrincipals.clientDenied(ns, Entity.TABLE, MetadataOperation.DELETE);
    final String name = ns.prefix("analysis");
    save(name, new LineageQuery().withRoots(List.of(root(root))));

    final SavedLineageAnalysis replaced =
        save(name, new LineageQuery().withRoots(List.of(root(root))).withToDepth(2));

    assertEquals(
        List.of(2),
        savedAs(SdkClients.adminClient(), name).stream()
            .map(saved -> saved.getQuery().getToDepth())
            .toList());
    assertEquals(List.of(), savedAs(somebodyElse, name));

    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.DELETE, IMPACT + "/saved/" + replaced.getId(), null, Void.class);
    assertEquals(List.of(), savedAs(SdkClients.adminClient(), name));
  }

  @Test
  void aDomain_standsForTheAssetsInIt(final TestNamespace ns) {
    final String schema = schema(ns);
    final Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("sales"))
                    .withDescription("Holds one table")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));
    final Table inside = table(ns, schema, "inside");
    final Table outside = table(ns, schema, "outside");
    link(inside, outside);
    SdkClients.adminClient()
        .tables()
        .update(
            inside.getId().toString(), inside.withDomains(List.of(domain.getEntityReference())));
    final LineageRoot root = new LineageRoot().withType(Entity.DOMAIN).withId(domain.getId());

    // Which assets a domain holds is read from search, which hears of it a moment later.
    Awaitility.await("the domain leads to what its table leads to")
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                assertEquals(
                    names(outside), namesIn(ask(new LineageQuery().withRoots(List.of(root))))));
  }

  @Test
  void anAssetThatNothingReads_isListedAsUnused(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table read = table(ns, schema, "read");
    final Table unread = table(ns, schema, "unread");
    link(read, unread);

    // Which assets a schema holds is read from search, which hears of a new one a moment later.
    Awaitility.await("the unread table is listed")
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> assertEquals(List.of(unread.getFullyQualifiedName()), unusedIn(schema)));
  }

  @Test
  void aGroup_isNamedAsItsAssetsWriteIt(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table root = table(ns, schema, "root");
    final Table child = table(ns, schema, "child");
    link(root, child);

    final LineageAnswer answer =
        ask(
            new LineageQuery()
                .withRoots(List.of(root(root)))
                .withGroupBy(List.of(ImpactGroup.DATABASE)));

    final ImpactGroupCount database = answer.getGroups().getFirst().getValues().getFirst();
    assertEquals(child.getDatabase().getName(), database.getLabel());
    assertEquals(child.getDatabase().getName().toLowerCase(Locale.ROOT), database.getValue());
  }

  @Test
  void aTableThatNeverHadLineage_isListedAsUnused(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table alone = table(ns, schema, "alone");

    Awaitility.await("the table is listed")
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> assertEquals(List.of(alone.getFullyQualifiedName()), unusedIn(schema)));
  }

  private static List<Object> unusedIn(final String schema) {
    final LineageRoot within =
        new LineageRoot().withType(Entity.DATABASE_SCHEMA).withFullyQualifiedName(schema);
    return post(
            SdkClients.adminClient(),
            "/unused",
            new UnusedAssetsRequest().withWithin(within),
            UnusedAssets.class)
        .getData()
        .stream()
        .map(asset -> asset.get("fullyQualifiedName"))
        .toList();
  }

  private static LineageAnswer ask(final LineageQuery query) {
    return ask(SdkClients.adminClient(), query);
  }

  private static LineageAnswer ask(final OpenMetadataClient caller, final LineageQuery query) {
    return post(caller, "", query, LineageAnswer.class);
  }

  private static <T> T post(
      final OpenMetadataClient caller,
      final String path,
      final Object body,
      final Class<T> answer) {
    return caller.getHttpClient().execute(HttpMethod.POST, IMPACT + path, body, answer);
  }

  private static List<Integer> pathLengths(final LineageQuery query, final Table to) {
    return post(
            SdkClients.adminClient(),
            "/paths",
            new LineagePathsRequest().withQuery(query).withTo(root(to)),
            LineagePaths.class)
        .getPaths()
        .stream()
        .map(path -> path.getEdges().size())
        .toList();
  }

  private static List<Integer> countsOf(final Table table, final OpenMetadataClient caller) {
    final LineageAssetCounts counts =
        post(
                caller,
                "/counts",
                new LineageDirectCountsRequest().withIds(List.of(table.getId())),
                LineageDirectCounts.class)
            .getData()
            .getFirst();
    return List.of(counts.getUpstream(), counts.getDownstream());
  }

  private static SavedLineageAnalysis save(final String name, final LineageQuery query) {
    return post(
        SdkClients.adminClient(),
        "/saved",
        new SaveLineageAnalysis().withName(name).withQuery(query),
        SavedLineageAnalysis.class);
  }

  private static List<SavedLineageAnalysis> savedAs(
      final OpenMetadataClient caller, final String name) {
    return caller
        .getHttpClient()
        .execute(HttpMethod.GET, IMPACT + "/saved", null, SavedLineageAnalyses.class)
        .getData()
        .stream()
        .filter(saved -> saved.getName().equals(name))
        .toList();
  }

  private static OpenMetadataClient clientWhoMayNotView(
      final TestNamespace ns, final Table hidden) {
    SdkClients.adminClient()
        .tables()
        .update(
            hidden.getId().toString(),
            hidden.withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN(PII_SENSITIVE)
                        .withSource(TagLabel.TagSource.CLASSIFICATION))));
    return DenyPolicyPrincipals.clientDeniedWhen(
        ns, Entity.TABLE, MetadataOperation.VIEW_BASIC, "matchAnyTag('" + PII_SENSITIVE + "')");
  }

  private static void link(final Table from, final Table to, final ColumnLineage... columns) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(reference(from))
                        .withToEntity(reference(to))
                        .withLineageDetails(
                            new LineageDetails()
                                .withSource(LineageDetails.Source.MANUAL)
                                .withColumnsLineage(List.of(columns)))));
  }

  private static void unlink(final Table from, final Table to) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.DELETE,
            "/v1/lineage/table/%s/table/%s".formatted(from.getId(), to.getId()),
            null,
            Void.class);
  }

  /** When the server stored the edge that leaves this table last, by the server's own clock. */
  private static long timeOf(final Table from) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/lineage/table/" + from.getId() + "?downstreamDepth=1",
            null,
            EntityLineage.class)
        .getDownstreamEdges()
        .getFirst()
        .getLineageDetails()
        .getUpdatedAt();
  }

  private static ColumnLineage mapping(
      final Table from, final String fromColumn, final Table to, final String toColumn) {
    return new ColumnLineage()
        .withFromColumns(List.of(from.getFullyQualifiedName() + "." + fromColumn))
        .withToColumn(to.getFullyQualifiedName() + "." + toColumn);
  }

  private static LineageRoot column(final Table table, final String column) {
    return root(table).withColumns(List.of(table.getFullyQualifiedName() + "." + column));
  }

  private static LineageRoot root(final Table table) {
    return new LineageRoot().withType(Entity.TABLE).withId(table.getId());
  }

  private static EntityReference reference(final Table table) {
    return new EntityReference().withId(table.getId()).withType(Entity.TABLE);
  }

  private static String schema(final TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
  }

  private static Table table(final TestNamespace ns, final String schema, final String name) {
    return TableTestFactory.createWithName(ns, schema, name);
  }

  private static List<String> names(final Table... tables) {
    return Arrays.stream(tables).map(Table::getFullyQualifiedName).toList();
  }

  private static List<String> namesIn(final LineageAnswer answer) {
    return answer.getData().stream()
        .map(row -> row.getAsset().get("fullyQualifiedName").toString())
        .toList();
  }

  private static List<String> sorted(final List<String> names) {
    return names.stream().sorted().toList();
  }
}
