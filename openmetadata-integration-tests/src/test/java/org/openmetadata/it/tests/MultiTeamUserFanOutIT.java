/*
 *  Copyright 2021 Collate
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.factories.TeamHierarchyTestFactory.departmentUnderDivision;
import static org.openmetadata.it.factories.TeamHierarchyTestFactory.userInGroups;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.StatementScopes;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * Issue #19778: reading a user resolved the team hierarchy one {@code Team} entity at a time, once
 * per team the user belonged to, and every one of those reads pulled its own {@code defaultRoles},
 * {@code parents}, {@code policies} and {@code domains}. A member of 100 groups therefore paid
 * about a thousand {@code entity_relationship} queries for a single read, and the reporter measured
 * page loads going from seconds to minutes.
 *
 * <p>The statement count must be driven by the depth of the hierarchy, not by how many teams sit at
 * the bottom of it. The semantics that walk has to keep are pinned separately, in {@link
 * TeamHierarchyInheritanceIT}.
 *
 * <p>The counter keeps only the statements of the measured read, a request whose URI path holds
 * the user's own name, so concurrent requests are not counted.
 */
@ExtendWith(TestNamespaceExtension.class)
class MultiTeamUserFanOutIT {

  private static final String USER_FIELDS = "teams,roles,domains,personas,defaultPersona";
  private static final String RELATIONSHIP_TABLE = "entity_relationship";

  /**
   * A read issues 38 relationship statements against a four-level hierarchy, whatever the team
   * count: the user's own fields plus a fixed number per level for the two ancestry walks. The
   * bound leaves room for an honest new lookup or another level while still failing loudly if the
   * per-team walk ever comes back -- that was 448 statements for a 40-group user.
   */
  private static final int MAX_RELATIONSHIP_QUERIES = 60;

  @Test
  void readingAUserCostsTheSameWhateverTheTeamCount(TestNamespace ns) {
    Team department = departmentUnderDivision(ns, "fanout", null);
    String narrowUser = userInGroups(ns, "narrow", department, 2);
    String wideUser = userInGroups(ns, "wide", department, 30);

    int narrow = relationshipQueriesToRead(narrowUser);
    int wide = relationshipQueriesToRead(wideUser);

    assertTrue(narrow > 0, "The counter must observe the user read");
    assertEquals(
        narrow,
        wide,
        "Fifteen times the teams must not cost more queries: the hierarchy walk is batched per "
            + "level, so only its depth may show up in the statement count");
    assertTrue(
        wide <= MAX_RELATIONSHIP_QUERIES,
        "A read must stay bounded by the hierarchy depth, was " + wide + " statements");
  }

  private int relationshipQueriesToRead(String userName) {
    OpenMetadataClient admin = SdkClients.adminClient();
    // Warm the entity and auth caches so the count reflects a steady-state request rather than the
    // first one after a write.
    admin.users().getByName(userName, USER_FIELDS);
    try (SqlQueryCounter counter =
        SqlQueryCounter.forRequests(
            Entity.getJdbi(),
            RELATIONSHIP_TABLE,
            StatementScopes.requestPathContains("users/name/" + userName))) {
      admin.users().getByName(userName, USER_FIELDS);
      return counter.count();
    }
  }
}
