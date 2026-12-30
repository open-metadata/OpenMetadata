package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.openmetadata.service.exception.BadCursorException;

class EntityRepositoryCursorTest {
  private static final EntityRepository<?> REPOSITORY =
      Mockito.mock(EntityRepository.class, Mockito.CALLS_REAL_METHODS);
  private static final String HISTORY_ID = "8a7c1f0e-2b3d-4e5f-9a1b-2c3d4e5f6a7b";

  @Test
  void issuedCursorParsesToItsFields() {
    Map<String, String> cursor = REPOSITORY.parseCursorMap("{\"name\":\"a.b\",\"id\":\"42\"}");

    assertEquals("a.b", cursor.get("name"));
    assertEquals("42", cursor.get("id"));
  }

  @Test
  void nullFieldInCursorStaysNull() {
    Map<String, String> cursor = REPOSITORY.parseCursorMap("{\"name\":null,\"id\":\"42\"}");

    assertNull(cursor.get("name"));
    assertEquals("42", cursor.get("id"));
  }

  @Test
  void emptyCursorStartsFromTheFirstRow() {
    Map<String, String> cursor = REPOSITORY.parseCursorMap("");

    assertEquals("", cursor.get("name"));
    assertEquals("", cursor.get("id"));
  }

  @Test
  void absentCursorHasNoFields() {
    Map<String, String> cursor = REPOSITORY.parseCursorMap(null);

    assertNull(cursor.get("name"));
    assertNull(cursor.get("id"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "[1,2]", "null", "\"name\"", "42", "{\"name\":1}", "{\"id\":{}}"})
  void cursorTheServerDidNotIssueIsABadRequest(String decodedCursor) {
    assertThrows(BadCursorException.class, () -> REPOSITORY.parseCursorMap(decodedCursor));
  }

  @Test
  void issuedHistoryCursorDecodesToUpdatedAtAndId() {
    String decoded = "1700000000000:%s".formatted(HISTORY_ID);

    assertEquals(decoded, EntityRepository.decodeAndValidateCursor(encode(decoded)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "abc", "123:", ":%s", "abc:%s", "123:not-a-uuid"})
  void historyCursorTheServerDidNotIssueIsABadRequest(String decodedTemplate) {
    String cursor = encode(decodedTemplate.formatted(HISTORY_ID));

    assertThrows(BadCursorException.class, () -> EntityRepository.decodeAndValidateCursor(cursor));
  }

  private static String encode(String decoded) {
    return Base64.getUrlEncoder().encodeToString(decoded.getBytes(StandardCharsets.UTF_8));
  }
}
