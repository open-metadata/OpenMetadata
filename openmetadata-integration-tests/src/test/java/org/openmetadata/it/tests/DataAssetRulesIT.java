package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.EntityRulesUtil;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * The server half of playwright/e2e/Features/DataAssetRules{Enabled,Disabled}.spec.ts: with every
 * system Data Asset Rule on, an asset takes one team owner, one domain, one data product and (a
 * Table) one glossary term, and keeps its data products in its domain; with every rule off, it
 * takes users and a team together, several domains, data products from any domain and several
 * glossary terms. The rules are enforced in EntityRepository for every entity type; a Table, a
 * Topic, a database service and a glossary term stand in for the specs' types.
 *
 * <p>Isolated: the rules are server-wide, so nothing else may run while they are switched. Each
 * test restores the settings it found.
 */
// Switches every system Data Asset Rule on or off for the whole server
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class DataAssetRulesIT {

  private static final String DOMAIN_RULE = "Data Product Domain Validation";

  /** An entity patched through its collection, e.g. {@code tables} or {@code services/...}. */
  private record Asset(String collection, UUID id) {
    String path() {
      return "/v1/" + collection + "/" + id;
    }
  }

  @Test
  void rulesOn_acceptOneValueAndRejectASecond(TestNamespace ns) throws Throwable {
    Fixtures f = new Fixtures(ns);
    withAllRules(
        true,
        () -> {
          for (Asset asset : List.of(f.table(), f.topic(), f.service())) {
            patch(asset, owners(f.team));
            assertEquals(Set.of(f.team.getId()), ids(asset, "owners"));
            assertRejected(asset, owners(f.users.getFirst(), f.team));
            assertRejected(asset, owners(f.team, f.otherTeam));

            patch(asset, domains(f.domain));
            assertRejected(asset, domains(f.domain, f.otherDomain));
            assertEquals(Set.of(f.domain.getId()), ids(asset, "domains"));
          }
          for (Asset asset : List.of(f.table(), f.topic())) {
            patch(asset, domains(f.domain));
            patch(asset, dataProducts(f.product));
            assertRejected(asset, dataProducts(f.product, f.sameDomainProduct));
            assertEquals(Set.of(f.product.getId()), ids(asset, "dataProducts"));
          }

          Asset table = f.table();
          patch(table, glossaryTerms(f.term));
          assertRejected(table, glossaryTerms(f.term, f.otherTerm));
          // The glossary-term rule names tables only.
          Asset topic = f.topic();
          patch(topic, glossaryTerms(f.term, f.otherTerm));
          assertEquals(2, ids(topic, "tags").size());

          Asset glossaryTerm = f.glossaryTerm();
          patch(glossaryTerm, domains(f.domain));
          assertRejected(glossaryTerm, domains(f.domain, f.otherDomain));
        });
  }

  @Test
  void rulesOff_acceptSeveralOwnersDomainsDataProductsAndGlossaryTerms(TestNamespace ns)
      throws Throwable {
    Fixtures f = new Fixtures(ns);
    withAllRules(
        false,
        () -> {
          for (Asset asset : List.of(f.table(), f.topic(), f.service())) {
            patch(asset, owners(f.users.getFirst(), f.users.getLast(), f.team));
            assertEquals(
                Set.of(f.users.getFirst().getId(), f.users.getLast().getId(), f.team.getId()),
                ids(asset, "owners"));

            patch(asset, domains(f.domain, f.otherDomain));
            assertEquals(Set.of(f.domain.getId(), f.otherDomain.getId()), ids(asset, "domains"));

            patch(asset, glossaryTerms(f.term, f.otherTerm));
            assertEquals(2, ids(asset, "tags").size());
          }
          for (Asset asset : List.of(f.table(), f.topic())) {
            patch(asset, domains(f.domain));
            // Two products, one of them from a domain the asset is not in.
            patch(asset, dataProducts(f.product, f.otherDomainProduct));
            assertEquals(
                Set.of(f.product.getId(), f.otherDomainProduct.getId()),
                ids(asset, "dataProducts"));
          }

          Asset glossaryTerm = f.glossaryTerm();
          patch(glossaryTerm, domains(f.domain, f.otherDomain));
          assertEquals(
              Set.of(f.domain.getId(), f.otherDomain.getId()), ids(glossaryTerm, "domains"));
        });
  }

  @Test
  void rulesOn_rejectMovingAnAssetAwayFromItsDataProductsDomain(TestNamespace ns) throws Throwable {
    Fixtures f = new Fixtures(ns);
    withAllRules(
        true,
        () -> {
          Asset table = f.table();
          patch(table, domains(f.domain));
          patch(table, dataProducts(f.product));

          InvalidRequestException rejected =
              assertThrows(
                  InvalidRequestException.class, () -> patch(table, domains(f.otherDomain)));
          assertTrue(rejected.getMessage().contains(DOMAIN_RULE), rejected.getMessage());
          assertEquals(Set.of(f.domain.getId()), ids(table, "domains"));
          assertEquals(Set.of(f.product.getId()), ids(table, "dataProducts"));
        });
  }

  @Test
  void domainRule_decidesWhetherADataProductTakesAnAssetFromAnotherDomain(TestNamespace ns)
      throws Throwable {
    Fixtures f = new Fixtures(ns);
    Asset table = f.table();
    patch(table, domains(f.domain));
    BulkAssets request = new BulkAssets().withAssets(List.of(ref(table, "table")));

    withAllRules(
        true,
        () ->
            assertThrows(
                InvalidRequestException.class, () -> addAssets(f.otherDomainProduct, request)));
    assertEquals(Set.of(), ids(table, "dataProducts"));

    withAllRules(
        false,
        () -> {
          assertEquals(ApiStatus.SUCCESS, addAssets(f.otherDomainProduct, request).getStatus());
          assertEquals(Set.of(f.otherDomainProduct.getId()), ids(table, "dataProducts"));
        });
  }

  /** Runs {@code body} with every system rule switched {@code on}, then restores the settings. */
  private static void withAllRules(boolean on, Executable body) throws Throwable {
    OpenMetadataClient client = SdkClients.adminClient();
    String original = JsonUtils.pojoToJson(EntityRulesUtil.getEntityRulesSettings(client));
    Settings switched = JsonUtils.readValue(original, Settings.class);
    EntityRulesSettings rules =
        JsonUtils.convertValue(switched.getConfigValue(), EntityRulesSettings.class);
    rules.getEntitySemantics().stream()
        .filter(rule -> rule.getProvider() == ProviderType.SYSTEM)
        .forEach(rule -> rule.setEnabled(on));
    EntityRulesUtil.updateSettings(client, switched.withConfigValue(rules));
    try {
      body.execute();
    } finally {
      EntityRulesUtil.updateSettings(client, JsonUtils.readValue(original, Settings.class));
    }
  }

  private static void patch(Asset asset, String jsonPatch) throws Exception {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            asset.path(),
            jsonPatch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  private static void assertRejected(Asset asset, String jsonPatch) {
    InvalidRequestException rejected =
        assertThrows(InvalidRequestException.class, () -> patch(asset, jsonPatch));
    assertTrue(rejected.getMessage().contains("validation failed"), rejected.getMessage());
  }

  /** The ids in one of the asset's reference fields ({@code tags} reads their FQNs). */
  private static Set<Object> ids(Asset asset, String field) throws Exception {
    String json =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, asset.path() + "?fields=" + field, null);
    List<Object> values = new ArrayList<>();
    for (JsonNode node : JsonUtils.readTree(json).path(field)) {
      values.add(
          node.has("tagFQN")
              ? node.get("tagFQN").asText()
              : UUID.fromString(node.get("id").asText()));
    }
    return Set.copyOf(values);
  }

  private static String replace(String path, String value) {
    return "[{\"op\":\"add\",\"path\":\"/" + path + "\",\"value\":" + value + "}]";
  }

  private static String refs(List<EntityReference> refs) {
    return JsonUtils.pojoToJson(refs);
  }

  private static String owners(Object... owners) {
    List<EntityReference> refs = new ArrayList<>();
    for (Object owner : owners) {
      refs.add(
          owner instanceof Team team
              ? new EntityReference().withId(team.getId()).withType("team")
              : new EntityReference().withId(((User) owner).getId()).withType("user"));
    }
    return replace("owners", refs(refs));
  }

  private static String domains(Domain... domains) {
    return replace(
        "domains",
        refs(
            Arrays.stream(domains)
                .map(d -> new EntityReference().withId(d.getId()).withType("domain"))
                .toList()));
  }

  private static String dataProducts(DataProduct... products) {
    return replace(
        "dataProducts",
        refs(
            Arrays.stream(products)
                .map(p -> new EntityReference().withId(p.getId()).withType("dataProduct"))
                .toList()));
  }

  private static String glossaryTerms(GlossaryTerm... terms) {
    String labels =
        Arrays.stream(terms)
            .map(
                t ->
                    "{\"tagFQN\":"
                        + JsonUtils.pojoToJson(t.getFullyQualifiedName())
                        + ",\"source\":\"Glossary\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}")
            .collect(Collectors.joining(",", "[", "]"));
    return replace("tags", labels);
  }

  private static EntityReference ref(Asset asset, String type) {
    return new EntityReference().withId(asset.id()).withType(type);
  }

  private static BulkOperationResult addAssets(DataProduct product, BulkAssets request)
      throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataProducts/" + product.getFullyQualifiedName() + "/assets/add",
            request,
            BulkOperationResult.class);
  }

  /** Owners, domains, data products and glossary terms to assign, created once per test. */
  private static final class Fixtures {
    private final TestNamespace ns;
    final List<User> users;
    final Team team;
    final Team otherTeam;
    final Domain domain;
    final Domain otherDomain;
    final DataProduct product;
    final DataProduct sameDomainProduct;
    final DataProduct otherDomainProduct;
    final Glossary glossary;
    final GlossaryTerm term;
    final GlossaryTerm otherTerm;
    private int assets;

    Fixtures(TestNamespace ns) {
      this.ns = ns;
      users =
          List.of(
              UserTestFactory.createUser(ns, "owner_a"), UserTestFactory.createUser(ns, "owner_b"));
      team = team("team_a");
      otherTeam = team("team_b");
      domain = domain("domain_a");
      otherDomain = domain("domain_b");
      product = product("product_a", domain);
      sameDomainProduct = product("product_a2", domain);
      otherDomainProduct = product("product_b", otherDomain);
      glossary = GlossaryTestFactory.createSimple(ns);
      term = GlossaryTermTestFactory.createWithName(ns, glossary, "term_a");
      otherTerm = GlossaryTermTestFactory.createWithName(ns, glossary, "term_b");
    }

    Asset table() {
      Table table =
          TableTestFactory.createWithName(
              ns,
              DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName(),
              "table_" + ++assets);
      return new Asset("tables", table.getId());
    }

    Asset topic() {
      return new Asset("topics", TopicTestFactory.createSimple(ns).getId());
    }

    Asset service() {
      return new Asset(
          "services/databaseServices", DatabaseServiceTestFactory.createPostgres(ns).getId());
    }

    Asset glossaryTerm() {
      return new Asset(
          "glossaryTerms",
          GlossaryTermTestFactory.createWithName(ns, glossary, "ruled_" + ++assets).getId());
    }

    private Team team(String name) {
      return SdkClients.adminClient()
          .teams()
          .create(new CreateTeam().withName(ns.prefix(name)).withTeamType(TeamType.GROUP));
    }

    private Domain domain(String name) {
      return SdkClients.adminClient()
          .domains()
          .create(
              new CreateDomain()
                  .withName(ns.prefix(name))
                  .withDescription("Data Asset Rules " + name)
                  .withDomainType(DomainType.AGGREGATE));
    }

    private DataProduct product(String name, Domain in) {
      return SdkClients.adminClient()
          .dataProducts()
          .create(
              new CreateDataProduct()
                  .withName(ns.prefix(name))
                  .withDescription("Data Asset Rules " + name)
                  .withDomains(List.of(in.getFullyQualifiedName())));
    }
  }
}
