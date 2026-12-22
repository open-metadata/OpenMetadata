/*
 *  Copyright 2025 Collate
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.mcp.util.PageCursor;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.auth.CatalogSecurityContext;

/**
 * Pins the keyset arm of the unified pagination contract. {@code get_test_definitions} pages with
 * the repository's native {@code listAfter} cursor, so the tool must surface {@code paging.after} as
 * an opaque keyset {@code nextCursor} (identical wire shape to the offset tools) while a last page
 * with no {@code after} emits neither {@code hasMore} nor {@code nextCursor}.
 */
class TestDefinitionsToolTest {

  @ParameterizedTest
  @ValueSource(strings = {"TABLE", "unknown"})
  void refusedCallerIsAuthorizedBeforePreparingTheListing(String entityType) {
    Authorizer authorizer = mock(Authorizer.class);
    CatalogSecurityContext context =
        new CatalogSecurityContext(() -> "caller", "https", "JWT", Set.of());
    PolicyDeniedException refusal = new PolicyDeniedException("ViewBasic denied");
    doThrow(refusal).when(authorizer).authorize(any(), any(), any());
    doThrow(new AssertionError("A refused request must not compile a list scope"))
        .when(authorizer)
        .listScope(any(), any(), any());

    try (var entities = mockStatic(Entity.class)) {
      assertThatThrownBy(
              () ->
                  new TestDefinitionsTool()
                      .execute(authorizer, context, Map.of("entityType", entityType)))
          .isSameAs(refusal);
    }
  }

  @Test
  void nativeAfterBecomesKeysetNextCursorAndTotalSurfaces() {
    Map<String, Object> page = new HashMap<>();
    page.put("data", List.of(Map.of("name", "columnValuesToBeUnique")));
    page.put("paging", Map.of("after", "AFTER_TOKEN_123", "total", 42));

    TestDefinitionsTool.attachPagingContract(page);

    assertThat(page.get("total")).isEqualTo(42);
    assertThat(page.get("hasMore")).isEqualTo(Boolean.TRUE);
    Optional<PageCursor.Cursor> decoded = PageCursor.decode((String) page.get("nextCursor"));
    assertThat(decoded).isPresent();
    assertThat(decoded.get().isOffset()).isFalse();
    assertThat(decoded.get().after()).isEqualTo("AFTER_TOKEN_123");
    ToolOutputSchemas.assertMatchesOutputSchema("get_test_definitions", page);
  }

  @Test
  void lastPageWithoutAfterEmitsNoCursor() {
    Map<String, Object> page = new HashMap<>();
    Map<String, Object> paging = new HashMap<>();
    paging.put("total", 42);
    page.put("paging", paging);

    TestDefinitionsTool.attachPagingContract(page);

    assertThat(page).doesNotContainKey("nextCursor").doesNotContainKey("hasMore");
    assertThat(page.get("total")).isEqualTo(42);
  }
}
