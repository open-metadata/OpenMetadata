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
package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class AccessScopeTest {

  @Test
  void userScopeRequiresNonNullSubjectAndDetectsAdmin() {
    assertThrows(NullPointerException.class, () -> AccessScope.forUser(null));
    assertThrows(NullPointerException.class, () -> AccessScope.forSecurityContext(null));

    SubjectContext regular =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);
    AccessScope userScope = AccessScope.forUser(regular);
    assertFalse(userScope.isSystem());
    assertEquals(regular, userScope.subjectOrNull());
    assertTrue(userScope.requiresUserPolicyPushdown());

    SubjectContext admin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);
    AccessScope adminScope = AccessScope.forUser(admin);
    assertFalse(adminScope.isSystem());
    assertEquals(admin, adminScope.subjectOrNull());
    assertFalse(adminScope.requiresUserPolicyPushdown());
  }

  @Test
  void systemScopeRequiresNonBlankReasonAndNeverTriggersUserPolicyPushdown() {
    assertThrows(NullPointerException.class, () -> AccessScope.system(null));
    assertThrows(IllegalArgumentException.class, () -> AccessScope.system(""));
    assertThrows(IllegalArgumentException.class, () -> AccessScope.system("   "));

    AccessScope systemScope = AccessScope.system("background-reindexing");
    assertTrue(systemScope.isSystem());
    assertNull(systemScope.subjectOrNull());
    assertFalse(systemScope.requiresUserPolicyPushdown());
  }
}
