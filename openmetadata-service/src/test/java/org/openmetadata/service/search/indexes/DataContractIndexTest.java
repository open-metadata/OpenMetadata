package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.ContractSecurity;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.TermsOfUse;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.RestoreEntityStatics;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;

@ExtendWith(RestoreEntityStatics.class)
class DataContractIndexTest {
  private static final List<String> FREE_FORM_FIELDS =
      List.of(
          "schema",
          "semantics",
          "qualityExpectations",
          "odcsQualityRules",
          "odcsElementExtensions",
          "odcsPreservedFields",
          "contractUpdates",
          "sla",
          "security",
          "termsOfUse");

  private static SearchRepository previousRepository;

  private final Table orders = ordersIn("finance");
  private EntityRepository<Table> tables;

  @BeforeAll
  static void initSearchRepository() {
    previousRepository = Entity.getSearchRepository();
    Entity.setSearchRepository(mock(SearchRepository.class));
  }

  @AfterAll
  static void restoreSearchRepository() {
    Entity.setSearchRepository(previousRepository);
  }

  @BeforeEach
  @SuppressWarnings("unchecked")
  void registerGovernedTables() {
    tables = mock(EntityRepository.class);
    Entity.registerEntity(Table.class, Entity.TABLE, tables);
    when(tables.get(any(), any(UUID.class), any(), eq(Include.ALL), eq(true))).thenReturn(orders);
  }

  private static Table ordersIn(final String domain) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withDomains(List.of(ref(Entity.DOMAIN, domain)));
  }

  private static EntityReference ref(String type, String name) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(type)
        .withName(name)
        .withFullyQualifiedName("svc.db.schema." + name);
  }

  private static DataContract contract() {
    return new DataContract()
        .withId(UUID.randomUUID())
        .withName("orders_contract")
        .withFullyQualifiedName("svc.db.schema.orders.dataContract_orders_contract")
        .withEntity(ref(Entity.TABLE, "orders"))
        .withOwners(List.of(ref(Entity.USER, "alice")));
  }

  @Test
  void buildDoc_setsEntityReferenceWithDisplayName() {
    Map<String, Object> doc = new DataContractIndex(contract()).buildSearchIndexDoc();

    EntityReference entity = (EntityReference) doc.get("entity");
    assertEquals(Entity.TABLE, entity.getType());
    assertEquals("svc.db.schema.orders", entity.getFullyQualifiedName());
    assertEquals("orders", entity.getDisplayName(), "displayName falls back to name");
    assertEquals(Entity.DATA_CONTRACT, doc.get("entityType"));
    assertEquals(List.of("alice"), doc.get("ownerName"));
  }

  @Test
  void buildDoc_minimalContract_hasNoNulls() {
    DataContract minimal =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName("c")
            .withFullyQualifiedName("svc.db.schema.t.dataContract_c")
            .withEntity(ref(Entity.TABLE, "t"));

    Map<String, Object> doc = new DataContractIndex(minimal).buildSearchIndexDoc();

    assertNull(doc.get("testSuite"));
    assertEquals(List.of(), doc.get("owners"));
    assertEquals(List.of(), doc.get("reviewers"));
  }

  @Test
  void buildDoc_excludesFreeFormBlocks() {
    DataContract heavy =
        contract()
            .withOdcsPreservedFields(
                new ObjectMapper()
                    .createObjectNode()
                    .putObject("arbitraryFutureFields")
                    .put("vendorKey", true))
            .withSla(new ContractSLA())
            .withSecurity(new ContractSecurity())
            .withTermsOfUse(new TermsOfUse().withContent("terms"));

    Map<String, Object> doc = new DataContractIndex(heavy).buildSearchIndexDoc();

    for (String field : FREE_FORM_FIELDS) {
      assertFalse(doc.containsKey(field), field + " must not reach the search doc");
    }
  }

  @Test
  void everyDocKeyIsMapped() throws Exception {
    JsonNode properties;
    try (InputStream in =
        getClass().getResourceAsStream("/elasticsearch/en/data_contract_index_mapping.json")) {
      properties = new ObjectMapper().readTree(in).path("mappings").path("properties");
    }
    Set<String> mapped = new HashSet<>();
    properties.fieldNames().forEachRemaining(mapped::add);

    Map<String, Object> doc = new DataContractIndex(contract()).buildSearchIndexDoc();

    Set<String> unmapped = new HashSet<>(doc.keySet());
    unmapped.removeAll(mapped);
    assertTrue(unmapped.isEmpty(), "doc keys missing from mapping (dynamic mapping): " + unmapped);
  }

  // A contract has no domains of its own; without these, search shows it to every domain (#39191).
  @Test
  void buildDoc_holdsTheDomainsOfTheGovernedEntity() {
    assertEquals(List.of("finance"), indexedDomains(contract()));
  }

  // Bulk sinks build documents on pooled threads, where a read is answered by what an earlier
  // document read unless it is made in a fresh scope.
  @Test
  void buildDoc_readsTheGovernedEntityAsItIsNow() {
    final Table beforeItsMove = ordersIn("sales");
    when(tables.get(any(), any(UUID.class), any(), eq(Include.ALL), eq(true)))
        .thenAnswer(ignored -> FreshReadScope.isActive() ? orders : beforeItsMove);

    assertEquals(List.of("finance"), indexedDomains(contract()));
  }

  // Reading the governed entity for each contract would take most of the time of a reindex.
  @Test
  void aBatchReadsItsGovernedEntitiesTogether() {
    final DataContract contract = contract().withEntity(orders.getEntityReference());
    final DataContract orphan = contract();
    when(tables.get(any(), anyList(), any(), eq(Include.ALL))).thenReturn(List.of(orders));
    final Map<String, Object> batch = new HashMap<>();

    ReindexingUtil.populateDocBuildContext(batch, Entity.DATA_CONTRACT, List.of(contract, orphan));

    assertEquals(
        Map.of(contract.getId(), DocBuildContext.withDomains(orders.getDomains())),
        batch.get(BulkSink.DOC_BUILD_CONTEXT_KEY));
  }

  @Test
  void buildDoc_takesTheDomainsReadWithTheBatch() {
    final DocBuildContext context =
        DocBuildContext.withDomains(List.of(ref(Entity.DOMAIN, "marketing")));

    assertEquals(
        List.of("marketing"),
        domainNames(new DataContractIndex(contract()).buildSearchIndexDoc(context)));
  }

  // A document without domains is one that every domain-only user can find.
  @Test
  void buildDoc_failsWhenTheGovernedEntityIsGone() {
    when(tables.get(any(), any(UUID.class), any(), eq(Include.ALL), eq(true)))
        .thenThrow(EntityNotFoundException.byMessage("table not found"));
    final DataContractIndex index = new DataContractIndex(contract());

    assertThrows(EntityNotFoundException.class, index::buildSearchIndexDoc);
  }

  private static List<String> indexedDomains(final DataContract contract) {
    return domainNames(new DataContractIndex(contract).buildSearchIndexDoc());
  }

  @SuppressWarnings("unchecked")
  private static List<String> domainNames(final Map<String, Object> doc) {
    final List<EntityReference> domains = (List<EntityReference>) doc.get(Entity.FIELD_DOMAINS);
    return domains.stream().map(EntityReference::getName).toList();
  }
}
