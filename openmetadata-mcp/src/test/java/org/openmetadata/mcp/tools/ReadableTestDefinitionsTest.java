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
package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_BASIC;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TestDefinitionRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.ListCursors;
import org.openmetadata.service.util.RestUtil;

class ReadableTestDefinitionsTest {
  private static final String SECOND_BATCH = "second";
  private static final String THIRD_BATCH = "third";

  private final TestDefinitionRepository repository = mock(TestDefinitionRepository.class);
  private final Authorizer authorizer = mock(Authorizer.class);
  private final CatalogSecurityContext context =
      new CatalogSecurityContext(() -> "caller", "https", "JWT", Set.of());
  private final TestDefinition hidden = definition("hidden");

  @BeforeEach
  void checkEachRow() {
    when(authorizer.listScope(context, Entity.TEST_DEFINITION, List.of(VIEW_BASIC)))
        .thenReturn(CallerScope.eachRowChecked());
    doAnswer(
            call -> {
              ResourceContextInterface resource = call.getArgument(2);
              if (resource.getEntity() == hidden) {
                throw new PolicyDeniedException("ViewBasic denied");
              }
              return null;
            })
        .when(authorizer)
        .authorize(eq(context), any(), any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aFullPageGetsACursorOnlyWhenAnotherReadableRowFollows(boolean hasMore) {
    TestDefinition first = definition("first");
    when(repository.listAfter(isNull(), isNull(), any(), anyInt(), isNull()))
        .thenReturn(batch(List.of(hidden, first), SECOND_BATCH));
    when(repository.listAfter(isNull(), isNull(), any(), anyInt(), eq(SECOND_BATCH)))
        .thenReturn(batch(List.of(hidden), THIRD_BATCH));
    when(repository.listAfter(isNull(), isNull(), any(), anyInt(), eq(THIRD_BATCH)))
        .thenReturn(batch(List.of(hasMore ? definition("next") : hidden), null));
    when(repository.getCursorValue(eq(first), any(ListFilter.class))).thenReturn(first.getName());

    ResultList<TestDefinition> listed = page(1);

    assertThat(listed.getData()).containsExactly(first);
    assertThat(ListCursors.unseal(listed.getPaging().getAfter()))
        .isEqualTo(hasMore ? RestUtil.encodeCursor(first.getName()) : null);
    assertThat(listed.getPaging().getBefore()).isNull();
    assertThat(listed.getPaging().getTotal()).isNull();
  }

  @Test
  void theListingRefusesToScanPastTenThousandRowsForAPage() {
    AtomicInteger scanned = new AtomicInteger();
    when(repository.listAfter(isNull(), isNull(), any(), anyInt(), nullable(String.class)))
        .thenAnswer(
            call -> {
              int count = call.getArgument(3);
              int rowsSoFar = scanned.addAndGet(count);
              assertThat(rowsSoFar).isLessThanOrEqualTo(10_000);
              return batch(Collections.nCopies(count, hidden), Integer.toString(rowsSoFar));
            });

    assertThatThrownBy(() -> page(1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Too many test definitions");
    assertThat(scanned.get()).isEqualTo(10_000);
  }

  private ResultList<TestDefinition> page(int limit) {
    try (var entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.getEntityRepository(Entity.TEST_DEFINITION))
          .thenReturn(repository);
      return new ReadableTestDefinitions(authorizer, context, new ListFilter()).page(limit, null);
    }
  }

  private static ResultList<TestDefinition> batch(List<TestDefinition> rows, String after) {
    ResultList<TestDefinition> result = new ResultList<>(rows);
    result.setPaging(new Paging().withAfter(after).withTotal(rows.size()));
    return result;
  }

  private static TestDefinition definition(String name) {
    return new TestDefinition().withId(UUID.randomUUID()).withName(name);
  }
}
