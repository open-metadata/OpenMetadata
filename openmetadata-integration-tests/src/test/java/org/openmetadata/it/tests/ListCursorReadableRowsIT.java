package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.ListCursors;

/**
 * Paging cursors of a listing checked row by row point only at rows the caller may read, in both
 * directions and across runs of rows the caller may not read. Each test restricts its own user with
 * a deny rule on a tag of its own classification.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class ListCursorReadableRowsIT {
  private static final Pattern ROW_NAME = Pattern.compile("t\\d\\d_(?:vis|hid)");

  /** The layout entry of a row the restricted caller may not read. */
  private static final String UNREADABLE = "hid";

  /** Row layout in name order: runs of unreadable rows at the start, middle and end. */
  private static final String LAYOUT =
      "hid hid hid vis hid hid hid hid hid hid hid vis vis hid vis vis hid hid hid hid hid hid hid";

  /** Nothing in the listing is readable. */
  private static final String ALL_UNREADABLE = "hid hid hid hid hid hid";

  /** Readable rows to the end of the listing, so the last page is cut to the limit. */
  private static final String READABLE_TAIL = "hid vis vis hid vis vis vis vis";

  @Test
  void everyCursorOfARowFilteredListingNamesOnlyRowsTheCallerMayRead(final TestNamespace ns)
      throws Exception {
    assertTrue(ListCursors.sealsCursors(), "the test server seals cursors");
    assertCursorsOfLayout(fixture(ns, LAYOUT));
  }

  @Test
  void aLastPageCutToTheLimitStillOffersTheRowsLeftOut(final TestNamespace ns) throws Exception {
    assertCursorsOfLayout(fixture(ns, READABLE_TAIL));
  }

  @Test
  void aBotActingAsTheRestrictedUserSeesTheCursorsOfTheRestrictedUser(final TestNamespace ns)
      throws Exception {
    final Fixture fixture = fixture(ns, LAYOUT);
    final Fixture impersonated =
        fixture.withClient(ImpersonatingClients.actingAs(ns, fixture.restrictedUserName()));

    assertCursorsOfLayout(impersonated);
    final String plain = plainCursorOfFirstPage(impersonated);
    assertEquals(
        400,
        assertThrows(
                InvalidRequestException.class,
                () ->
                    listTables(
                        impersonated.client, impersonated.schema, "&limit=2&after=" + enc(plain)))
            .getStatusCode());
  }

  @Test
  void theIngestionBotPagesEveryRowInBothDirections(final TestNamespace ns) throws Exception {
    final Fixture fixture = fixture(ns, LAYOUT).withClient(SdkClients.ingestionBotClient());
    final List<JsonNode> pages = walkForward(fixture, 5);
    assertEquals(allRows(), rows(pages));
    final String before = pages.get(2).path("paging").path("before").asText(null);
    assertNotNull(before, pages.get(2).toString());
    assertEquals(
        names(pages.get(1)),
        names(listTables(fixture.client, fixture.schema, "&limit=5&before=" + enc(before))));
  }

  @Test
  void aListingWithNothingReadableEndsWithNoCursor(final TestNamespace ns) throws Exception {
    final Fixture fixture = fixture(ns, ALL_UNREADABLE);

    final JsonNode page = listTables(fixture.client, fixture.schema, "&limit=2");

    assertEquals(List.of(), names(page));
    assertFalse(page.path("paging").hasNonNull("after"), page.toString());
  }

  private static String plainCursorOfFirstPage(final Fixture fixture) throws Exception {
    final JsonNode first = listTables(fixture.client, fixture.schema, "&limit=2");
    final String sealed = first.path("paging").path("after").asText(null);
    assertNotNull(sealed, first.toString());
    return ListCursors.unseal(sealed);
  }

  private static List<String> allRows() {
    final String[] kinds = LAYOUT.split(" ");
    final List<String> every = new ArrayList<>();
    for (int i = 0; i < kinds.length; i++) {
      every.add(rowName(i, kinds[i]));
    }
    return every;
  }

  private static void assertCursorsOfLayout(final Fixture fixture) throws Exception {
    for (final int limit : List.of(1, 2, 3, 4, 7)) {
      final List<JsonNode> forward = walkForward(fixture, limit);
      assertEquals(fixture.visible, rows(forward), "forward pages with limit " + limit);
      assertCursorsNameOnlyReadableRows(forward);

      final List<JsonNode> nonEmpty = forward.stream().filter(p -> !names(p).isEmpty()).toList();
      final JsonNode last = nonEmpty.getLast();
      final List<JsonNode> backward = walkBackward(fixture, limit, last);
      assertCursorsNameOnlyReadableRows(backward);
      final List<String> expectedBack =
          fixture.visible.subList(0, fixture.visible.size() - names(last).size());
      assertEquals(expectedBack, inListingOrder(backward), "backward pages with limit " + limit);
    }
  }

  @Test
  void aPlainCursorIsRefusedWhenCursorsAreSealed(final TestNamespace ns) throws Exception {
    final Fixture fixture = fixture(ns, LAYOUT);
    final JsonNode first = listTables(fixture.client, fixture.schema, "&limit=2");
    final String sealed = first.path("paging").path("after").asText(null);
    assertNotNull(sealed, first.toString());
    assertTrue(ListCursors.isSealed(sealed), sealed);
    final String plain = ListCursors.unseal(sealed);
    assertFalse(ListCursors.isSealed(plain));

    final InvalidRequestException refusedAfter =
        assertThrows(
            InvalidRequestException.class,
            () -> listTables(fixture.client, fixture.schema, "&limit=2&after=" + enc(plain)));
    assertEquals(400, refusedAfter.getStatusCode());
    final InvalidRequestException refusedBefore =
        assertThrows(
            InvalidRequestException.class,
            () -> listTables(fixture.client, fixture.schema, "&limit=2&before=" + enc(plain)));
    assertEquals(400, refusedBefore.getStatusCode());
    assertEquals(
        fixture.visible.subList(names(first).size(), names(first).size() + 2),
        names(listTables(fixture.client, fixture.schema, "&limit=2&after=" + enc(sealed))));
  }

  @Test
  void anAdminAndAnUnrestrictedUserPageEveryRow(final TestNamespace ns) throws Exception {
    final Fixture fixture = fixture(ns, LAYOUT);
    final List<String> every = allRows();
    final OpenMetadataClient admin = SdkClients.adminClient();
    for (final OpenMetadataClient client : List.of(admin, unrestrictedUser(ns))) {
      final List<JsonNode> pages = walkForward(fixture.withClient(client), 5);
      assertEquals(every, rows(pages));
      final JsonNode secondPage = pages.get(1);
      final String before = secondPage.path("paging").path("before").asText(null);
      assertNotNull(before, secondPage.toString());
      if (client == admin) {
        assertFalse(ListCursors.isSealed(before), "an exact listing keeps plain cursors");
      }
      final JsonNode back = listTables(client, fixture.schema, "&limit=5&before=" + enc(before));
      assertEquals(names(pages.get(0)), names(back));
    }
  }

  private static List<JsonNode> walkForward(final Fixture fixture, final int limit)
      throws Exception {
    final List<JsonNode> pages = new ArrayList<>();
    String after = null;
    do {
      final JsonNode page =
          listTables(
              fixture.client,
              fixture.schema,
              "&limit=" + limit + (after == null ? "" : "&after=" + enc(after)));
      pages.add(page);
      after = page.path("paging").path("after").asText(null);
      assertTrue(pages.size() < 100, "forward paging does not end");
    } while (after != null);
    return pages;
  }

  private static List<JsonNode> walkBackward(
      final Fixture fixture, final int limit, final JsonNode from) throws Exception {
    final List<JsonNode> pages = new ArrayList<>();
    String before = from.path("paging").path("before").asText(null);
    while (before != null) {
      final JsonNode page =
          listTables(fixture.client, fixture.schema, "&limit=" + limit + "&before=" + enc(before));
      pages.add(page);
      before = page.path("paging").path("before").asText(null);
      assertTrue(pages.size() < 100, "backward paging does not end");
    }
    return pages;
  }

  /** The rows of backward pages, last page first, in listing order. */
  private static List<String> inListingOrder(final List<JsonNode> backward) {
    final List<String> ordered = new ArrayList<>();
    for (int i = backward.size() - 1; i >= 0; i--) {
      ordered.addAll(names(backward.get(i)));
    }
    return ordered;
  }

  private static void assertCursorsNameOnlyReadableRows(final List<JsonNode> pages) {
    for (final JsonNode page : pages) {
      for (final String direction : List.of("before", "after")) {
        final String cursor = page.path("paging").path(direction).asText(null);
        if (cursor != null) {
          assertTrue(ListCursors.isSealed(cursor), cursor);
          final String text =
              new String(
                  Base64.getUrlDecoder().decode(ListCursors.unseal(cursor)),
                  StandardCharsets.UTF_8);
          final Matcher named = ROW_NAME.matcher(text);
          assertTrue(named.find(), "cursor names no row: " + text);
          do {
            assertTrue(named.group().endsWith("_vis"), direction + " cursor names " + text);
          } while (named.find());
        }
      }
    }
  }

  private static Fixture fixture(final TestNamespace ns, final String layout) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final String tagFqn = restrictedTag(ns);
    final TestUser restricted = restrictedUser(ns, tagFqn);
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    final String[] kinds = layout.split(" ");
    final List<String> visible = new ArrayList<>();
    for (int i = 0; i < kinds.length; i++) {
      final boolean hidden = kinds[i].equals(UNREADABLE);
      final String name = rowName(i, kinds[i]);
      admin
          .tables()
          .create(
              new CreateTable()
                  .withName(name)
                  .withDatabaseSchema(schema.getFullyQualifiedName())
                  .withTags(hidden ? List.of(tag(tagFqn)) : List.of())
                  .withColumns(
                      List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
      if (!hidden) {
        visible.add(name);
      }
    }
    return new Fixture(restricted.client(), schema, visible, restricted.name());
  }

  private static String rowName(final int index, final String kind) {
    return String.format("t%02d_%s", index, kind);
  }

  private record Fixture(
      OpenMetadataClient client,
      DatabaseSchema schema,
      List<String> visible,
      String restrictedUserName) {
    Fixture withClient(final OpenMetadataClient other) {
      return new Fixture(other, schema, visible, restrictedUserName);
    }
  }

  private record TestUser(String name, OpenMetadataClient client) {}

  private static String restrictedTag(final TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName("lcr_" + UUID.randomUUID().toString().substring(0, 8))
                    .withDescription("Classification for list cursor tests"));
    ns.trackRoot(Entity.CLASSIFICATION, classification);
    final Tag tag =
        admin
            .tags()
            .create(
                new CreateTag()
                    .withName("restricted")
                    .withDescription("Tag a deny rule denies")
                    .withClassification(classification.getFullyQualifiedName()));
    return tag.getFullyQualifiedName();
  }

  private static TestUser restrictedUser(final TestNamespace ns, final String restrictedTag) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("lcrDenyRestricted"))
                    .withDescription("Denies tables with the restricted tag")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("denyRestricted")
                                .withResources(List.of(Entity.TABLE))
                                .withOperations(List.of(MetadataOperation.ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("matchAnyTag('" + restrictedTag + "')"))));
    ns.trackRoot(Entity.POLICY, policy);
    final Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("lcrDenyRestrictedRole"))
                    .withDescription("Role denying tables with the restricted tag")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    ns.trackRoot(Entity.ROLE, role);
    return user(ns, "restricted", List.of(role.getId()));
  }

  private static OpenMetadataClient unrestrictedUser(final TestNamespace ns) {
    return user(ns, "unrestricted", List.of()).client();
  }

  private static TestUser user(
      final TestNamespace ns, final String suffix, final List<UUID> roles) {
    final String name = "lcr_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8);
    final String email = name + "@test.openmetadata.org";
    ns.trackRoot(
        Entity.USER,
        SdkClients.adminClient()
            .users()
            .create(new CreateUser().withName(name).withEmail(email).withRoles(roles)));
    return new TestUser(name, SdkClients.createClient(email, email, new String[] {}));
  }

  private static TagLabel tag(final String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static JsonNode listTables(
      final OpenMetadataClient client, final DatabaseSchema schema, final String query)
      throws Exception {
    final String path = "/v1/tables?databaseSchema=" + enc(schema.getFullyQualifiedName()) + query;
    return JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null));
  }

  private static String enc(final String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static List<String> names(final JsonNode page) {
    final List<String> names = new ArrayList<>();
    page.path("data").forEach(row -> names.add(row.path("name").asText()));
    return names;
  }

  private static List<String> rows(final List<JsonNode> pages) {
    final List<String> rows = new ArrayList<>();
    pages.forEach(page -> rows.addAll(names(page)));
    return rows;
  }
}
