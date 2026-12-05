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

package org.openmetadata.service.datacontract.odcs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.ContractSecurity;
import org.openmetadata.schema.api.data.Policy;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.TermsOfUse;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportIssue;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.ODCSConverter;

class ODCSInheritanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PARENT_FQN = "Sales.sales_dp_contract";
  private final ODCSExportService exporter = new ODCSExportService(contract -> List.of());
  private final EntityReference table =
      new EntityReference()
          .withId(UUID.randomUUID())
          .withType(Entity.TABLE)
          .withName("orders")
          .withFullyQualifiedName("my_service.my_db.my_schema.orders");
  private final DataContract parent =
      new DataContract().withName("sales_dp_contract").withFullyQualifiedName(PARENT_FQN);

  @Test
  void aContractThatInheritsNothingHasNoInheritance() {
    DataContract own = contract().withSla(sla(12, null));

    assertNull(ODCSInheritance.of(own, parent));
    assertNull(ODCSInheritance.of(own.withSla(sla(12, true)), null));
    assertNull(ODCSInheritance.of(null, parent));
  }

  @Test
  void namesEveryInheritedSectionAndOnlyTheInheritedSemanticsRules() {
    DataContract effective =
        fullyInherited()
            .withSemantics(
                List.of(
                    new SemanticsRule().withName("hasOwner").withInherited(true),
                    new SemanticsRule().withName("hasDescription")));

    ODCSInheritance inheritance = ODCSInheritance.of(effective, parent);

    assertEquals(PARENT_FQN, inheritance.contract());
    assertEquals(List.of("sla", "security", "termsOfUse", "semantics"), inheritance.sections());
    assertEquals(List.of("hasOwner"), inheritance.semantics());
  }

  @Test
  void anOwnSectionIsNotNamedEvenWhenOthersAreInherited() {
    DataContract effective = fullyInherited().withSla(sla(12, null));

    assertEquals(
        List.of("security", "termsOfUse"), ODCSInheritance.of(effective, parent).sections());
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void anEffectiveExportCarriesTheInheritedPartsAndSaysWhereTheyComeFrom(String version) {
    JsonNode exported = exportEffective(fullyInherited(), version);

    assertEquals(24, exported.at("/slaProperties/0/value").asInt());
    assertEquals("analyst", exported.at("/roles/0/role").asText());
    assertEquals("terms-of-use", exported.at("/tags/0").asText());
    Map<String, JsonNode> properties = customProperties(exported);
    assertEquals(PARENT_FQN, properties.get(ODCSInheritance.FROM_PROPERTY).asText());
    assertEquals(
        List.of("sla", "security", "termsOfUse"),
        texts(properties.get(ODCSInheritance.SECTIONS_PROPERTY)));
    assertFalse(properties.containsKey(ODCSInheritance.SEMANTICS_PROPERTY));
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void anExportOfTheStoredContractCarriesNoMarker(String version) {
    JsonNode exported =
        exporter
            .export(contract().withSla(sla(12, null)), version, new ODCSExportContext("Sales", "M"))
            .requireValid();

    assertTrue(customProperties(exported).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void importingAnEffectiveExportStoresNoneOfTheInheritedParts(String version) {
    JsonNode exported = exportEffective(fullyInherited(), version);
    ODCSImportIssues issues = new ODCSImportIssues();

    ODCSImportService.Document document =
        ODCSImportService.read(JSON, exported, issues).orElseThrow();
    DataContract imported = toContract(document);

    assertNull(imported.getSla());
    assertNull(imported.getSecurity());
    assertNull(imported.getTermsOfUse());
    assertFalse(document.original().has("slaProperties"));
    assertFalse(document.original().has("roles"));
    assertFalse(document.original().has("tags"));
    assertFalse(document.original().has("customProperties"));
    List<String> messages = issues.toList().stream().map(ODCSImportIssue::getMessage).toList();
    assertTrue(
        messages.stream().anyMatch(message -> message.contains(PARENT_FQN)),
        () -> "The import report must say what was left out: " + messages);
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void importingAnEffectiveExportKeepsTheAssetsOwnSections(String version) {
    DataContract effective = fullyInherited().withSla(sla(12, null));

    DataContract imported =
        toContract(
            ODCSImportService.read(
                    JSON, exportEffective(effective, version), new ODCSImportIssues())
                .orElseThrow());

    assertNotNull(imported.getSla());
    assertEquals(12, imported.getSla().getRefreshFrequency().getInterval());
    assertNull(imported.getSecurity());
  }

  @Test
  void theMarkerIsAddedAfterTheContractsOwnCustomPropertiesAndOnlyTheMarkerIsRemoved() {
    ObjectNode document = JSON.createObjectNode().put("apiVersion", "v3.1.0");
    document.putArray("customProperties").addObject().put("property", "costCenter").put("value", 7);
    document.putArray("tags").add("gold").add("terms-of-use");
    document.putArray("slaProperties").addObject().put("property", "latency").put("value", 4);
    ODCSInheritance inheritance =
        new ODCSInheritance(PARENT_FQN, List.of("termsOfUse", "semantics"), List.of("hasOwner"));

    JsonNode marked = inheritance.mark(document);
    JsonNode own = ODCSInheritance.withoutInherited(marked, new ODCSImportIssues());

    assertEquals("costCenter", marked.at("/customProperties/0/property").asText());
    assertEquals(
        List.of("hasOwner"),
        texts(customProperties(marked).get(ODCSInheritance.SEMANTICS_PROPERTY)));
    assertEquals(1, own.path("customProperties").size());
    assertEquals("costCenter", own.at("/customProperties/0/property").asText());
    assertEquals(List.of("gold"), texts(own.path("tags")));
    assertTrue(own.has("slaProperties"), "an unmarked section must stay");
  }

  @Test
  void aDocumentWithoutTheMarkerIsImportedAsItIs() {
    ObjectNode document = JSON.createObjectNode().put("apiVersion", "v3.1.0");
    document.putArray("customProperties").addObject().put("property", "costCenter").put("value", 7);
    document.putArray("slaProperties").addObject().put("property", "latency").put("value", 4);
    ODCSImportIssues issues = new ODCSImportIssues();

    assertSame(document, ODCSInheritance.withoutInherited(document, issues));
    assertTrue(issues.toList().isEmpty());
  }

  private JsonNode exportEffective(DataContract effective, String version) {
    ODCSExportContext context =
        new ODCSExportContext("Sales", "Marketing")
            .withInheritance(ODCSInheritance.of(effective, parent));
    return exporter.export(effective, version, context).requireValid();
  }

  private DataContract toContract(ODCSImportService.Document document) {
    return ODCSConverter.fromODCS(
        document.contract(), table, null, ODCSImportIssues.discarding(), document.original());
  }

  private DataContract contract() {
    return new DataContract()
        .withId(UUID.randomUUID())
        .withName("sales_dp_contract - orders")
        .withEntityStatus(EntityStatus.DRAFT)
        .withEntity(table);
  }

  private DataContract fullyInherited() {
    return contract()
        .withSla(sla(24, true))
        .withSecurity(
            new ContractSecurity()
                .withInherited(true)
                .withDataClassification("Confidential")
                .withPolicies(
                    List.of(
                        new Policy().withAccessPolicy("analyst").withIdentities(List.of("alice")))))
        .withTermsOfUse(new TermsOfUse().withInherited(true).withContent("Internal only"));
  }

  private static ContractSLA sla(int hours, Boolean inherited) {
    return new ContractSLA()
        .withInherited(inherited)
        .withRefreshFrequency(
            new RefreshFrequency().withInterval(hours).withUnit(RefreshFrequency.Unit.HOUR));
  }

  private static Map<String, JsonNode> customProperties(JsonNode document) {
    Map<String, JsonNode> properties = new LinkedHashMap<>();
    for (JsonNode property : document.path("customProperties")) {
      properties.put(property.path("property").asText(), property.path("value"));
    }
    return properties;
  }

  private static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asText()));
    return values;
  }
}
