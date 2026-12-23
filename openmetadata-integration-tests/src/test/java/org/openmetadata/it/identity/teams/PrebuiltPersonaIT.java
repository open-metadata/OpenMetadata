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

package org.openmetadata.it.identity.teams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.ServerCaches;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreatePersona;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Personas shipped with the product: they carry the {@code system} provider, which protects them
 * from deletion and separates them from the personas users create.
 */
@ExtendWith(TestNamespaceExtension.class)
class PrebuiltPersonaIT {
  private static final String PREBUILT_PERSONA = "MarketplaceConsumer";
  private static final int ALL_PERSONAS = 1_000_000;

  @Test
  void shippedPersonaCarriesTheSystemProvider() {
    Persona shipped = SdkClients.adminClient().personas().getByName(PREBUILT_PERSONA);

    assertEquals(ProviderType.SYSTEM, shipped.getProvider());
  }

  @Test
  void systemPersonaCannotBeDeleted(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String systemId = createSystemPersona(ns).getId().toString();

    OpenMetadataException failure =
        assertBadRequest(
            () -> admin.personas().delete(systemId), "a system persona is not deletable");

    assertTrue(failure.getMessage().contains("can not be deleted"), failure.getMessage());
    assertEquals(ProviderType.SYSTEM, admin.personas().get(systemId).getProvider());
  }

  @Test
  void systemPersonaKeepsItsProviderOnUpdate(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona system = createSystemPersona(ns);
    String systemId = system.getId().toString();
    JsonNode toUserProvider =
        JsonUtils.readTree("[{\"op\": \"replace\", \"path\": \"/provider\", \"value\": \"user\"}]");

    assertBadRequest(
        () -> admin.personas().patch(systemId, toUserProvider),
        "PATCH cannot turn a system persona into a user one");
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/personas",
            new CreatePersona().withName(system.getName()).withDescription("changed"),
            Persona.class);

    Persona updated = admin.personas().get(systemId);
    assertEquals("changed", updated.getDescription());
    assertEquals(ProviderType.SYSTEM, updated.getProvider());
  }

  @Test
  void customPersonaCannotBeMadeSystem(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona custom = admin.personas().create(new CreatePersona().withName(ns.prefix("custom")));
    String customId = custom.getId().toString();
    // A second change, because a patch of the provider alone would not be stored anyway.
    JsonNode toSystem =
        JsonUtils.readTree(
            "[{\"op\": \"add\", \"path\": \"/provider\", \"value\": \"system\"},"
                + "{\"op\": \"add\", \"path\": \"/description\", \"value\": \"changed\"}]");

    assertBadRequest(
        () -> admin.personas().patch(customId, toSystem),
        "only personas shipped with the product are system ones");

    assertNotEquals(ProviderType.SYSTEM, admin.personas().get(customId).getProvider());
  }

  @Test
  void providerFiltersSeparateSystemFromUserCreatedPersonas(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona custom = admin.personas().create(new CreatePersona().withName(ns.prefix("custom")));
    Persona system = createSystemPersona(ns);

    List<UUID> systemIds = listedIds(admin, "provider");
    List<UUID> customIds = listedIds(admin, "excludeProvider");

    assertTrue(systemIds.contains(system.getId()), "provider=system lists the system one");
    assertFalse(systemIds.contains(custom.getId()), "provider=system leaves out the custom one");
    assertTrue(customIds.contains(custom.getId()), "excludeProvider=system lists the custom one");
    assertFalse(
        customIds.contains(system.getId()), "excludeProvider=system leaves out the system one");
  }

  @Test
  void teamsFieldNamesTheTeamsWhoseDefaultPersonaItIs(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona persona = admin.personas().create(new CreatePersona().withName(ns.prefix("persona")));
    Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("group"))
                    .withTeamType(TeamType.GROUP)
                    .withDefaultPersona(persona.getId()));

    Persona fetched = admin.personas().get(persona.getId().toString(), "teams");

    assertEquals(
        List.of(team.getId()), fetched.getTeams().stream().map(EntityReference::getId).toList());
  }

  /**
   * Only seeding marks a persona as a system one and no API can, so the provider of this test's own
   * persona is written with SQL. Interim (R2a) until {@code Seed} can create one.
   */
  private static Persona createSystemPersona(TestNamespace ns) {
    Persona persona =
        SdkClients.adminClient()
            .personas()
            .create(new CreatePersona().withName(ns.prefix("system")));
    String update =
        "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
            ? "UPDATE persona_entity SET json = JSON_SET(json, '$.provider', 'system') WHERE id = :id"
            : "UPDATE persona_entity SET json = jsonb_set(json, '{provider}', '\"system\"')"
                + " WHERE id = :id";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                assertEquals(
                    1,
                    handle.createUpdate(update).bind("id", persona.getId().toString()).execute()));
    ServerCaches.evict(Entity.PERSONA, persona.getId(), persona.getFullyQualifiedName());
    return persona;
  }

  private static List<UUID> listedIds(OpenMetadataClient admin, String providerFilter) {
    ListParams params =
        new ListParams()
            .setLimit(ALL_PERSONAS)
            .addQueryParam(providerFilter, ProviderType.SYSTEM.value());
    return admin.personas().list(params).getData().stream().map(Persona::getId).toList();
  }
}
