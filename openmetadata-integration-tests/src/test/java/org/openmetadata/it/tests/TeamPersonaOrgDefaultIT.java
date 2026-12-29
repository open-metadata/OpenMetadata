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

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreatePersona;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListParams;

/**
 * A team persona against the organization default persona, which is global: every user without a
 * default resolves to it, and its user count spans all users, so nothing may run alongside.
 * ADR:2026-12-17-a-users-default-persona-falls-back-to-their-team-persona
 */
// Sets the organization default persona and counts every user that resolves to it
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class TeamPersonaOrgDefaultIT {

  @Test
  void test_teamPersonaBeatsOrgDefaultAndLeavesItsUserCount(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Persona previousDefault = orgDefaultPersona(admin);
    Persona orgDefault =
        admin.personas().create(new CreatePersona().withName(ns.prefix("org")).withDefault(true));
    try {
      Persona teamPersona =
          admin.personas().create(new CreatePersona().withName(ns.prefix("team")));
      Team team =
          admin
              .teams()
              .create(
                  new CreateTeam()
                      .withName(ns.prefix("group"))
                      .withTeamType(TeamType.GROUP)
                      .withDefaultPersona(teamPersona.getId()));
      String localPart = "orgdefault" + ns.shortPrefix();
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(localPart)
                      .withEmail(localPart + "@test.openmetadata.org")
                      .withTeams(List.of(team.getId())));
      int countWhileInTeam = userCount(admin, orgDefault);
      String defaultWhileInTeam = defaultPersonaName(admin, user);

      User member = admin.users().get(user.getId().toString(), "teams");
      member.setTeams(new ArrayList<>());
      admin.users().update(member.getId().toString(), member);

      assertEquals(teamPersona.getName(), defaultWhileInTeam);
      assertEquals(orgDefault.getName(), defaultPersonaName(admin, user));
      assertEquals(countWhileInTeam + 1, userCount(admin, orgDefault));
    } finally {
      restoreOrgDefault(admin, previousDefault, orgDefault);
    }
  }

  private static Persona orgDefaultPersona(OpenMetadataClient admin) {
    return admin.personas().list(new ListParams().setLimit(1000)).getData().stream()
        .filter(persona -> Boolean.TRUE.equals(persona.getDefault()))
        .findFirst()
        .orElse(null);
  }

  private static void restoreOrgDefault(
      OpenMetadataClient admin, Persona previousDefault, Persona orgDefault) {
    Persona restored = previousDefault != null ? previousDefault : orgDefault;
    Persona current = admin.personas().get(restored.getId().toString());
    current.setDefault(previousDefault != null);
    admin.personas().update(current.getId().toString(), current);
  }

  private static int userCount(OpenMetadataClient admin, Persona persona) {
    return admin.personas().get(persona.getId().toString(), "userCount").getUserCount();
  }

  private static String defaultPersonaName(OpenMetadataClient admin, User user) {
    return admin
        .users()
        .get(user.getId().toString(), "defaultPersona")
        .getDefaultPersona()
        .getName();
  }
}
