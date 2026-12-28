package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

class ApprovalAssigneeRulesTest {
  private static final MessageParser.EntityLink TERM =
      new MessageParser.EntityLink(Entity.GLOSSARY_TERM, "glossary.term");
  private static final AssigneeRule REVIEWERS_ONLY =
      AssigneeRule.from("{\"addReviewers\":true,\"addOwners\":false}");

  private MockedStatic<Entity> entities;

  @BeforeEach
  void reviewedByATeamWhoseMembersCannotBeRead() {
    final EntityRepository<?> repository = mock(EntityRepository.class);
    when(repository.isSupportsReviewers()).thenReturn(true);
    final EntityInterface<?> term = mock(EntityInterface.class);
    when(term.getReviewers())
        .thenReturn(
            List.of(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.TEAM)
                    .withFullyQualifiedName("stewards")));
    entities = mockStatic(Entity.class);
    entities.when(() -> Entity.getEntityRepository(anyString())).thenReturn(repository);
    entities
        .when(
            () ->
                Entity.getEntity(
                    argThat(
                        (MessageParser.EntityLink link) ->
                            link != null && Entity.GLOSSARY_TERM.equals(link.getEntityType())),
                    anyString(),
                    any(Include.class)))
        .thenReturn(term);
    entities
        .when(
            () ->
                Entity.getEntity(
                    argThat(
                        (MessageParser.EntityLink link) ->
                            link != null && Entity.TEAM.equals(link.getEntityType())),
                    anyString(),
                    any(Include.class)))
        .thenThrow(new UnableToExecuteStatementException("connection reset"));
  }

  @AfterEach
  void close() {
    entities.close();
  }

  @Test
  void anOpenStepNeverTakesAnUnreadableTeamForNobody() {
    assertThrows(
        IllegalStateException.class,
        () ->
            ApprovalAssigneeRules.fromEntityStrictly(
                REVIEWERS_ONLY, TERM, List.of(), Set.of(), true));
  }

  @Test
  void aStepBeingOpenedCarriesOnWithoutTheTeam() {
    assertEquals(
        Set.of(),
        ApprovalAssigneeRules.fromEntity(REVIEWERS_ONLY, TERM, List.of(), Set.of(), true));
  }
}
