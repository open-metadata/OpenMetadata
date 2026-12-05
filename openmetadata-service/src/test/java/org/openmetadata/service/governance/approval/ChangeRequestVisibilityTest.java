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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.changeRequest.ChangeRevision;
import org.openmetadata.schema.governance.changeRequest.MembershipOperation;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility.MembershipPosition;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility.MembershipQuery;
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
  void openMembershipListingOnlyFetchesOneBoundedPage() {
    asAdmin();
    final UUID product = UUID.randomUUID();
    final List<ChangeRequest> open =
        IntStream.range(0, 101)
            .mapToObj(index -> request(ALICE, ChangeRequestStatus.PENDING, 200 - index))
            .toList();
    when(requests.listOpenByDataProduct(
            product, ChangeRequestService.openStatusValues(), Long.MAX_VALUE, "", 101))
        .thenReturn(open);

    final var page =
        ChangeRequestVisibility.listDataProductRequests(
            authorizer,
            securityContext,
            product,
            new MembershipQuery(true, 10, MembershipPosition.START));

    assertEquals(ids(open.subList(0, 10)), ids(page.data()));
    assertEquals(new MembershipPosition(191, open.get(9).getId().toString()), page.after());
    verify(requests, never()).listByDataProduct(any(), anyInt());
  }

  @Test
  void historyContinuesPastAnEntireUnreadablePageWithoutCheckingLookahead() {
    asAdmin();
    final UUID product = UUID.randomUUID();
    final List<String> statuses = ChangeRequestService.openStatusValues();
    doThrow(new ForbiddenException())
        .when(authorizer)
        .authorize(any(), any(), argThat(resource -> Entity.TABLE.equals(resource.getResource())));
    final List<ChangeRequest> candidates =
        new ArrayList<>(
            IntStream.range(0, 100)
                .mapToObj(
                    index ->
                        request(ALICE, ChangeRequestStatus.REJECTED, 500 - index)
                            .withEntityType(Entity.TABLE))
                .toList());
    final ChangeRequest readable = request(ALICE, ChangeRequestStatus.APPLIED, 400);
    candidates.add(readable);
    final MembershipPosition boundary =
        new MembershipPosition(401, candidates.get(99).getId().toString());
    when(requests.listHistoryByDataProduct(product, statuses, Long.MAX_VALUE, "", 101))
        .thenReturn(candidates);
    when(requests.listHistoryByDataProduct(
            product, statuses, boundary.updatedAt(), boundary.id(), 101))
        .thenReturn(List.of(readable));

    final var first =
        ChangeRequestVisibility.listDataProductRequests(
            authorizer,
            securityContext,
            product,
            new MembershipQuery(false, 1, MembershipPosition.START));

    assertTrue(first.data().isEmpty());
    assertEquals(boundary, first.after());
    verify(requests, never())
        .listHistoryByDataProduct(product, statuses, boundary.updatedAt(), boundary.id(), 101);

    final var second =
        ChangeRequestVisibility.listDataProductRequests(
            authorizer, securityContext, product, new MembershipQuery(false, 1, first.after()));

    assertEquals(ids(List.of(readable)), ids(second.data()));
    assertNull(second.after());
  }

  @Test
  void aShortPageContinuesFromItsLastScannedRowNotFromTheLookahead() {
    final ChangeRequest hidden = request(ALICE, ChangeRequestStatus.REJECTED, 20);
    final ChangeRequest visible = request(ALICE, ChangeRequestStatus.REJECTED, 20);
    final ChangeRequest boundary = request(ALICE, ChangeRequestStatus.REJECTED, 20);
    final ChangeRequest lookahead = request(ALICE, ChangeRequestStatus.REJECTED, 20);
    final var page =
        ChangeRequestVisibility.scanMembershipPage(
            List.of(hidden, visible, boundary, lookahead),
            2,
            3,
            row -> row.equals(visible) || row.equals(lookahead));

    assertEquals(List.of(visible), page.data());
    assertEquals(new MembershipPosition(20, boundary.getId().toString()), page.after());
  }

  @Test
  void projectsOnlyMatchingGatedMembershipAddsAndRemoves() {
    UUID product = UUID.randomUUID();
    MutationOp edit =
        new MutationOp()
            .withField(Entity.FIELD_DATA_PRODUCTS)
            .withKey(product.toString())
            .withGated(true)
            .withOp(MutationOpType.ADD);
    ChangeRevision revision = new ChangeRevision().withOps(List.of(edit));

    assertEquals(
        MembershipOperation.ADD, ChangeRequestVisibility.membershipOperation(product, revision));
    edit.setOp(MutationOpType.REMOVE);
    assertEquals(
        MembershipOperation.REMOVE, ChangeRequestVisibility.membershipOperation(product, revision));
    assertNull(ChangeRequestVisibility.membershipOperation(UUID.randomUUID(), revision));
    edit.setOp(MutationOpType.SET);
    assertNull(ChangeRequestVisibility.membershipOperation(product, revision));
    edit.setOp(MutationOpType.ADD);
    edit.setGated(false);
    assertNull(ChangeRequestVisibility.membershipOperation(product, revision));
    assertNull(ChangeRequestVisibility.membershipOperation(product, null));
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

  private static List<UUID> ids(List<ChangeRequest> list) {
    return list.stream().map(ChangeRequest::getId).toList();
  }
}
