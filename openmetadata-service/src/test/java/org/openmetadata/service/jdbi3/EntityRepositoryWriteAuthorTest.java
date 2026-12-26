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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.util.JsonPatchUtils;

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

  /** A row whose entity was deleted while the import ran is refused alone, not the whole batch. */
  @Test
  void anImportedRowWhoseEntityIsGoneIsRefusedAlone() throws ReflectiveOperationException {
    final TableRepository repository = taggableRepository();
    doReturn(List.of()).when(repository).get(any(), anyList(), any(), any());
    final Table original = new Table().withId(UUID.randomUUID()).withName("gone");

    assertEquals(
        Set.of(0),
        repository
            .refusedImportedTagRows(
                List.of(original),
                List.of(new Table().withName("gone")),
                ChangeActor.recorded("alice", null))
            .keySet());
  }

  /** The account named admin, stored without admin rights, answers for the tags it writes. */
  @Test
  void theAdminAccountWithoutAdminRightsAnswersForTheTagsItWrites()
      throws ReflectiveOperationException {
    final TableRepository repository = taggableRepository();
    final Authorizer refusing = mock(Authorizer.class);
    doThrow(new AuthorizationException("refused"))
        .when(refusing)
        .authorizeActor(any(), any(), any());
    final Table original = new Table().withId(UUID.randomUUID()).withName("t");
    final Table updated =
        new Table()
            .withId(original.getId())
            .withName("t")
            .withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN("Guarded.Tag")
                        .withSource(TagLabel.TagSource.CLASSIFICATION)
                        .withLabelType(TagLabel.LabelType.MANUAL)
                        .withState(TagLabel.State.CONFIRMED)));

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.findEntityByNameOrNull(Entity.USER, ADMIN, Include.ALL))
          .thenReturn(new User().withName(ADMIN).withIsAdmin(false));
      entities.when(Entity::getAuthorizer).thenReturn(refusing);

      assertThrows(
          AuthorizationException.class,
          () ->
              repository.authorizeTagWrite(
                  original,
                  updated,
                  ChangeActor.recorded(ADMIN, null),
                  JsonPatchUtils.StoredLabels.REPLACED));
    }
  }

  private static TableRepository taggableRepository() throws ReflectiveOperationException {
    final TableRepository repository = mock(TableRepository.class, CALLS_REAL_METHODS);
    final var supportsTags = EntityRepository.class.getDeclaredField("supportsTags");
    supportsTags.setAccessible(true);
    supportsTags.set(repository, true);
    final var entityType = EntityRepository.class.getDeclaredField("entityType");
    entityType.setAccessible(true);
    entityType.set(repository, Entity.TABLE);
    return repository;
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
