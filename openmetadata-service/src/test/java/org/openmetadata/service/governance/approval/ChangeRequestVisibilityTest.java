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

package org.openmetadata.service.governance.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.EntityRelationshipNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GovernanceDAOs.ChangeRequestDAO;
import org.openmetadata.service.jdbi3.GovernanceDAOs.ChangeRevisionDAO;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

/**
 * Unit tests for the change request list visibility rules, focused on the open-group whole-set
 * read that keeps open requests from being hidden by closed ones.
 */
class ChangeRequestVisibilityTest {
  private static final String ADMIN = "admin";
  private static final String ALICE = "alice";
  private static final String BOB = "bob";
  private static final UUID ENTITY_ID = UUID.randomUUID();
  private static final UUID DELETED_ENTITY_ID = UUID.randomUUID();
  private static final UUID HALF_DELETED_ENTITY_ID = UUID.randomUUID();
  private static final int LIMIT = 50;

  private MockedStatic<Entity> entity;
  private MockedStatic<SubjectContext> subjectContextStatic;
  private ChangeRequestDAO requests;
  private ChangeRevisionDAO revisions;
  private Authorizer authorizer;
  private SecurityContext securityContext;
  private SubjectContext adminSubject;
  private SubjectContext plainSubject;

  @BeforeEach
  void setUp() {
    CollectionDAO dao = mock(CollectionDAO.class);
    requests = mock(ChangeRequestDAO.class);
    revisions = mock(ChangeRevisionDAO.class);
    when(dao.changeRequestDAO()).thenReturn(requests);
    when(dao.changeRevisionDAO()).thenReturn(revisions);
    when(revisions.findByIds(any())).thenReturn(List.of());

    EntityRepository<Glossary> glossaryRepository = mock(EntityRepository.class);
    when(glossaryRepository.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(glossaryRepository.get(any(), any(), any(), any(RelationIncludes.class), anyBoolean()))
        .thenReturn(new Glossary().withId(ENTITY_ID));
    when(glossaryRepository.get(
            any(), eq(DELETED_ENTITY_ID), any(), any(RelationIncludes.class), anyBoolean()))
        .thenThrow(new EntityNotFoundException("glossary " + DELETED_ENTITY_ID + " not found"));
    when(glossaryRepository.get(
            any(), eq(HALF_DELETED_ENTITY_ID), any(), any(RelationIncludes.class), anyBoolean()))
        .thenThrow(new EntityRelationshipNotFoundException("no glossary contains the term"));
    TaskRepository taskRepository = mock(TaskRepository.class);

    entity = mockStatic(Entity.class);
    entity.when(Entity::getCollectionDAO).thenReturn(dao);
    entity
        .when(() -> Entity.getEntityRepository(eq(Entity.GLOSSARY)))
        .thenAnswer(i -> glossaryRepository);
    entity.when(() -> Entity.getEntityRepository(eq(Entity.TASK))).thenAnswer(i -> taskRepository);
    entity.when(() -> Entity.getEntities(any(), anyString(), any())).thenReturn(List.of());

    adminSubject = mock(SubjectContext.class);
    when(adminSubject.isAdmin()).thenReturn(true);
    plainSubject = mock(SubjectContext.class);
    when(plainSubject.isAdmin()).thenReturn(false);
    when(plainSubject.isOwner(any())).thenReturn(false);
    when(plainSubject.isReviewer(any())).thenReturn(false);
    subjectContextStatic = mockStatic(SubjectContext.class);

    authorizer = mock(Authorizer.class);
    Principal principal = mock(Principal.class);
    when(principal.getName()).thenReturn(ALICE);
    securityContext = mock(SecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(principal);
  }

  @AfterEach
  void tearDown() {
    subjectContextStatic.close();
    entity.close();
  }

  private void asAdmin() {
    subjectContextStatic
        .when(() -> SubjectContext.getSubjectContext(ADMIN))
        .thenReturn(adminSubject);
    when(securityContext.getUserPrincipal().getName()).thenReturn(ADMIN);
  }

  private void asAlice() {
    subjectContextStatic
        .when(() -> SubjectContext.getSubjectContext(ALICE))
        .thenReturn(plainSubject);
    when(securityContext.getUserPrincipal().getName()).thenReturn(ALICE);
  }

  private ChangeRequest request(String requester, ChangeRequestStatus status, long updatedAt) {
    return new ChangeRequest()
        .withId(UUID.randomUUID())
        .withEntityType(Entity.GLOSSARY)
        .withEntityId(ENTITY_ID)
        .withEntityFullyQualifiedName("g." + ENTITY_ID)
        .withRequestedBy(requester)
        .withStatus(status)
        .withActiveRevisionId(UUID.randomUUID())
        .withActiveRevisionNumber(1)
        .withTaskId(UUID.randomUUID())
        .withCreatedAt(updatedAt)
        .withUpdatedAt(updatedAt);
  }

  private List<ChangeRequest> bobPending(int count, long baseUpdatedAt) {
    return IntStream.range(0, count)
        .mapToObj(i -> request(BOB, ChangeRequestStatus.PENDING, baseUpdatedAt + i))
        .toList();
  }

  @Test
  void openGroupReadsTheWholeOpenSetWithTheStatusFilteredQuery() {
    asAdmin();
    List<ChangeRequest> pending = bobPending(2, 1000L);
    when(requests.listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues())))
        .thenReturn(pending);

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, ENTITY_ID, null, true, LIMIT);

    assertEquals(new java.util.HashSet<>(ids(pending)), new java.util.HashSet<>(ids(result)));
    verify(requests)
        .listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues()));
    verify(requests, never()).listByEntity(any(), anyInt());
  }

  @Test
  void openGroupKeepsOpenRequestsThatClosedHistoryWouldHaveHidden() {
    asAdmin();
    // 51 closed requests (bumped updatedAt) plus 4 pending older than all of them, as in the bug
    // report: without the status filter the newest 50 are all closed and the 4 pending are hidden.
    // The open group reads the whole open set, so all 4 open ones surface.
    List<ChangeRequest> pending =
        IntStream.range(0, 4)
            .mapToObj(i -> request(BOB, ChangeRequestStatus.PENDING, 100L + i))
            .toList();
    when(requests.listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues())))
        .thenReturn(pending);

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, ENTITY_ID, null, true, LIMIT);

    assertEquals(
        new java.util.HashSet<>(ids(pending)),
        new java.util.HashSet<>(ids(result)),
        "the 4 open requests must all surface");
    verify(requests)
        .listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues()));
    verify(requests, never()).listByEntity(any(), anyInt());
  }

  @Test
  void openGroupAppliesVisibilityOverTheWholeSet() {
    asAlice();
    // Bob holds many open requests; alice's own open request is older than all of them. The open
    // group reads every open row, so alice's own request survives the visibility filter even
    // though it would have fallen outside a limited page cut before the filter.
    List<ChangeRequest> bobs = bobPending(LIMIT, 10_000L);
    ChangeRequest alices = request(ALICE, ChangeRequestStatus.PENDING, 1L);
    List<ChangeRequest> all = new java.util.ArrayList<>(bobs);
    all.add(alices);
    when(requests.listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues())))
        .thenReturn(all);

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, ENTITY_ID, null, true, LIMIT);

    assertEquals(List.of(alices.getId()), ids(result), "alice's own request must not be lost");
  }

  @Test
  void openGroupSortsByUpdatedAtDesc() {
    asAdmin();
    // listByEntitiesAndStatuses has no ORDER BY; the open group returns newest first.
    ChangeRequest older = request(BOB, ChangeRequestStatus.PENDING, 100L);
    ChangeRequest newer = request(BOB, ChangeRequestStatus.PENDING, 200L);
    ChangeRequest newest = request(BOB, ChangeRequestStatus.PENDING, 300L);
    when(requests.listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues())))
        .thenReturn(List.of(older, newest, newer));

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, ENTITY_ID, null, true, LIMIT);

    assertEquals(List.of(newest.getId(), newer.getId(), older.getId()), ids(result));
  }

  @Test
  void noStatusGroupFallsBackToTheLegacyDaoQuery() {
    asAdmin();
    List<ChangeRequest> all =
        List.of(
            request(BOB, ChangeRequestStatus.APPLIED, 1L),
            request(BOB, ChangeRequestStatus.PENDING, 2L));
    when(requests.listByEntity(eq(ENTITY_ID), eq(LIMIT))).thenReturn(all);

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, ENTITY_ID, null, false, LIMIT);

    assertEquals(ids(all), ids(result));
    verify(requests).listByEntity(eq(ENTITY_ID), eq(LIMIT));
    verify(requests, never()).listByEntitiesAndStatuses(any(), any());
  }

  @Test
  void openGroupRejectedWhenCombinedWithRequestedBy() {
    asAlice();
    List<ChangeRequest> mine = List.of(request(ALICE, ChangeRequestStatus.PENDING, 1L));
    when(requests.listByRequester(eq(ALICE), eq(LIMIT))).thenReturn(mine);

    assertThrows(
        BadRequestException.class,
        () -> ChangeRequestVisibility.list(authorizer, securityContext, null, ALICE, true, LIMIT));
    verify(requests, never()).listByRequester(any(), anyInt());
  }

  @Test
  void requestedByWithoutOpenGroupUsesTheRequesterQuery() {
    asAlice();
    List<ChangeRequest> mine = List.of(request(ALICE, ChangeRequestStatus.PENDING, 1L));
    when(requests.listByRequester(eq(ALICE), eq(LIMIT))).thenReturn(mine);

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, null, ALICE, false, LIMIT);

    assertEquals(ids(mine), ids(result));
    verify(requests).listByRequester(eq(ALICE), eq(LIMIT));
    verify(requests, never()).listByEntity(any(), anyInt());
    verify(requests, never()).listByEntitiesAndStatuses(any(), any());
  }

  @Test
  void listRequiresAnEntityOrRequesterFilter() {
    asAdmin();
    assertThrows(
        BadRequestException.class,
        () -> ChangeRequestVisibility.list(authorizer, securityContext, null, null, false, LIMIT));
  }

  @Test
  void emptyEntityReturnsNothing() {
    asAdmin();
    when(requests.listByEntitiesAndStatuses(
            eq(List.of(ENTITY_ID.toString())), eq(ChangeRequestService.openStatusValues())))
        .thenReturn(List.of());

    List<ChangeRequest> result =
        ChangeRequestVisibility.list(authorizer, securityContext, ENTITY_ID, null, true, LIMIT);

    assertTrue(result.isEmpty());
  }

  private static Stream<Arguments> entitiesThatCannotBeRead() {
    return Stream.of(
        Arguments.of(Named.of("deleted", DELETED_ENTITY_ID)),
        Arguments.of(
            Named.of("deleted before its relationships were read", HALF_DELETED_ENTITY_ID)));
  }

  @ParameterizedTest
  @MethodSource("entitiesThatCannotBeRead")
  void aTaskWhoseEntityCannotBeReadIsListedWithoutItsValues(UUID entityId) {
    asAlice();
    ChangeRequest gone = request(BOB, ChangeRequestStatus.CANCELLED, 1L).withEntityId(entityId);
    Task task = new Task().withId(gone.getTaskId()).withPayload(Map.of("value", "proposed"));
    when(requests.listByTaskIds(List.of(task.getId().toString()))).thenReturn(List.of(gone));

    ChangeRequestVisibility.withoutUnreadableValues(authorizer, securityContext, List.of(task));

    assertNull(task.getPayload());
  }

  @Test
  void aRequestWhoseEntityWasDeletedIsRefusedToOtherUsers() {
    asAlice();
    ChangeRequest gone =
        onDeletedEntity(request(BOB, ChangeRequestStatus.CANCELLED, 1L)).withTaskId(null);

    assertThrows(
        ForbiddenException.class,
        () -> ChangeRequestVisibility.requireVisible(authorizer, securityContext, gone));
  }

  private static ChangeRequest onDeletedEntity(ChangeRequest request) {
    return request
        .withEntityId(DELETED_ENTITY_ID)
        .withEntityFullyQualifiedName("g." + DELETED_ENTITY_ID);
  }

  private static List<UUID> ids(List<ChangeRequest> list) {
    return list.stream().map(ChangeRequest::getId).toList();
  }
}
