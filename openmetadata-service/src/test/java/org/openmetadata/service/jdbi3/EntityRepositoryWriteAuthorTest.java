/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.ChangeActor;

/** Which authors answer to the checks a repository adds to a write. */
class EntityRepositoryWriteAuthorTest {
  private static final String ADMIN = Entity.ADMIN_USER_NAME;

  @Test
  void aUserAnswersForItsWrite() {
    assertTrue(EntityRepository.answersForWrite(ChangeActor.recorded("alice", null)));
  }

  @Test
  void theAuthorOfASystemWriteDoesNotAnswer() {
    assertFalse(EntityRepository.answersForWrite(ChangeActor.system("alice", "governance-bot")));
  }

  @Test
  void theAdminAccountAnswersOnlyWhenItExistsWithoutAdminRights() {
    assertTrue(adminAnswersWhenStoredAs(new User().withName(ADMIN).withIsAdmin(false)));
    assertTrue(adminAnswersWhenStoredAs(new User().withName(ADMIN)));
    assertFalse(adminAnswersWhenStoredAs(new User().withName(ADMIN).withIsAdmin(true)));
    assertFalse(adminAnswersWhenStoredAs(null));
  }

  private static boolean adminAnswersWhenStoredAs(final User account) {
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.findEntityByNameOrNull(Entity.USER, ADMIN, Include.ALL))
          .thenReturn(account);
      return EntityRepository.answersForWrite(ChangeActor.recorded(ADMIN, null));
    }
  }
}
