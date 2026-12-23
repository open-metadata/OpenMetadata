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
import org.openmetadata.it.util.SdkClients;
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

/**
 * Personas shipped with the product: they carry the {@code system} provider, which protects them
 * from deletion and separates them from the personas users create.
 */
@ExtendWith(TestNamespaceExtension.class)
class PrebuiltPersonaIT {
  private static final String PREBUILT_PERSONA = "MarketplaceConsumer";
  private static final int ALL_PERSONAS = 1_000_000;

  @Test
  void prebuiltPersonaCannotBeDeleted() {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona prebuilt = admin.personas().getByName(PREBUILT_PERSONA);
    String prebuiltId = prebuilt.getId().toString();

    OpenMetadataException failure =
        assertBadRequest(
            () -> admin.personas().delete(prebuiltId), "a system persona is not deletable");

    assertTrue(failure.getMessage().contains("can not be deleted"), failure.getMessage());
    assertEquals(ProviderType.SYSTEM, admin.personas().get(prebuiltId).getProvider());
  }

  @Test
  void prebuiltPersonaKeepsItsProviderOnUpdate() {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona prebuilt = admin.personas().getByName(PREBUILT_PERSONA);
    String prebuiltId = prebuilt.getId().toString();
    JsonNode toUserProvider =
        JsonUtils.readTree("[{\"op\": \"replace\", \"path\": \"/provider\", \"value\": \"user\"}]");

    assertBadRequest(
        () -> admin.personas().patch(prebuiltId, toUserProvider),
        "PATCH cannot turn a system persona into a user one");
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/personas",
            new CreatePersona()
                .withName(prebuilt.getName())
                .withDisplayName(prebuilt.getDisplayName())
                .withDescription(prebuilt.getDescription()),
            Persona.class);

    assertEquals(ProviderType.SYSTEM, admin.personas().get(prebuiltId).getProvider());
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
  void providerFiltersSeparatePrebuiltFromUserCreatedPersonas(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona custom = admin.personas().create(new CreatePersona().withName(ns.prefix("custom")));
    Persona prebuilt = admin.personas().getByName(PREBUILT_PERSONA);

    List<UUID> prebuiltIds = listedIds(admin, "provider");
    List<UUID> customIds = listedIds(admin, "excludeProvider");

    assertTrue(prebuiltIds.contains(prebuilt.getId()), "provider=system lists the prebuilt one");
    assertFalse(prebuiltIds.contains(custom.getId()), "provider=system leaves out the custom one");
    assertTrue(customIds.contains(custom.getId()), "excludeProvider=system lists the custom one");
    assertFalse(
        customIds.contains(prebuilt.getId()), "excludeProvider=system leaves out the prebuilt one");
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

  private static List<UUID> listedIds(OpenMetadataClient admin, String providerFilter) {
    ListParams params =
        new ListParams()
            .setLimit(ALL_PERSONAS)
            .addQueryParam(providerFilter, ProviderType.SYSTEM.value());
    return admin.personas().list(params).getData().stream().map(Persona::getId).toList();
  }
}
