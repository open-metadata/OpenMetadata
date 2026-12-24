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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.slf4j.LoggerFactory;

class OntologyBindingAccessLogTest {
  private final Authorizer authorizer = mock(Authorizer.class);
  private final EntityRepository<Database> repository = mock(EntityRepository.class);
  private final Access access = new Access(null, null);
  private Logger logger;
  private Level level;
  private ListAppender<ILoggingEvent> appender;

  @BeforeEach
  void setUp() {
    logger = (Logger) LoggerFactory.getLogger(OntologyBindingAccess.class);
    level = logger.getLevel();
    logger.setLevel(Level.DEBUG);
    appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    when(repository.getEntityType()).thenReturn(Entity.DATABASE);
    when(repository.getEntityClass()).thenReturn(Database.class);
    when(repository.getFields(any(String.class))).thenReturn(new Fields(Set.of()));
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(appender);
    logger.setLevel(level);
  }

  @Test
  void aTargetHiddenFromTheReaderIsLoggedByCountAndNeverById() {
    final Database first = new Database().withId(UUID.randomUUID());
    final Database second = new Database().withId(UUID.randomUUID());
    when(repository.get(any(), any(List.class), any(), any(Include.class)))
        .thenReturn(List.of(first, second));
    doThrow(new AuthorizationException("denied")).when(authorizer).authorize(any(), any(), any());

    final var viewable =
        new OntologyBindingAccess(authorizer, type -> repository)
            .viewable(access, Entity.DATABASE, List.of(first.getId(), second.getId()));

    assertTrue(viewable.isEmpty());
    assertEquals(
        List.of("Binding target of type database: 2 of 2 are hidden from the reader"), messages());
    assertFalse(messages().toString().contains(first.getId().toString()));
  }

  @Test
  void aSingleTargetTheReaderCannotReadIsLoggedWithoutItsId() {
    final UUID id = UUID.randomUUID();
    when(repository.get(any(), any(UUID.class), any(), any(Include.class), any(Boolean.class)))
        .thenReturn(new Database().withId(id));
    doThrow(new AuthorizationException("denied")).when(authorizer).authorize(any(), any(), any());

    final var readable =
        new OntologyBindingAccess(authorizer, type -> repository)
            .readable(access, Entity.DATABASE, id);

    assertTrue(readable.isEmpty());
    assertEquals(
        List.of("A binding target of type database is unavailable to the current reader"),
        messages());
  }

  private List<String> messages() {
    return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }
}
