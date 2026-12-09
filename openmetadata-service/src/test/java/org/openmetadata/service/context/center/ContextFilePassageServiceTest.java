package org.openmetadata.service.context.center;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.ContextFilePassage;
import org.openmetadata.schema.api.data.ContextFilePassages;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorIndexService.ChunkHit;
import org.openmetadata.service.search.vector.client.EmbeddingUnavailableException;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class ContextFilePassageServiceTest {
  private static final String FIRST_CHUNK = "Preface ".repeat(380).strip();
  private static final String TEXT = FIRST_CHUNK + "\nThe recovery site is Oslo | Norway.";
  private static final String QUERY = "recovery";

  private final ContextFile file = new ContextFile().withId(UUID.randomUUID()).withName("plan");
  private final ContextFileRepository repository = mock(ContextFileRepository.class);
  private final SearchRepository search = mock(SearchRepository.class);
  private final VectorIndexService vectors = mock(VectorIndexService.class);
  private final SecurityContext securityContext = mock(SecurityContext.class);
  private final SubjectContext subject = new SubjectContext(new User().withName("reader"), null);
  private final ContextFilePassageService service =
      new ContextFilePassageService(repository, () -> search);

  @Test
  void keepsMatchingHitsInRankOrder() throws IOException {
    when(repository.getCanonicalText(file)).thenReturn(TEXT);
    enableEmbeddings();
    when(vectors.requireChunkHitsByParent(file.getId().toString(), QUERY, 5, subject))
        .thenReturn(rankedHits());

    final var result = searchAsReader();
    assertEquals(file.getId(), result.getFileId());
    assertEquals(file.getName(), result.getFileName());
    assertEquals(2, result.getPassageCount());
    assertEquals(
        List.of(1, 0), result.getPassages().stream().map(ContextFilePassage::getIndex).toList());
    assertEquals("The recovery site is Oslo | Norway.", result.getPassages().getFirst().getText());
  }

  private static List<ChunkHit> rankedHits() {
    return List.of(
        new ChunkHit(0, 2, "plan | Old text | chunk 1/2"),
        new ChunkHit(1, 2, "plan | The recovery site is Oslo | Norway. | chunk 2/2"),
        new ChunkHit(0, 1, "plan | " + FIRST_CHUNK + " | chunk 1/1"),
        new ChunkHit(2, 3, "plan | Removed text | chunk 3/3"));
  }

  @Test
  void blankTextHasNoPassages() {
    when(repository.getCanonicalText(file)).thenReturn(" \t\n");
    enableEmbeddings();

    final var result = service.searchPassages(file, securityContext, QUERY, 5);
    assertEquals(0, result.getPassageCount());
    assertEquals(List.of(), result.getPassages());
    assertReadIsNotFound(0);
  }

  @Test
  void readsTheCurrentPassageWithoutEmbeddings() {
    when(repository.getCanonicalText(file)).thenReturn(TEXT);

    final var result = service.readPassage(file, securityContext, 1);
    final var passage = result.getPassages().getFirst();
    assertEquals(2, result.getPassageCount());
    assertEquals(1, passage.getIndex());
    assertEquals("The recovery site is Oslo | Norway.", passage.getText());
    assertReadIsNotFound(2);
  }

  @Test
  void searchReturns503WhenEmbeddingIsDisabledOrTheVectorIndexIsMissing() {
    assertSearchIsUnavailable();
    when(search.isVectorEmbeddingEnabled()).thenReturn(true);
    assertSearchIsUnavailable();
  }

  @ParameterizedTest
  @MethodSource("searchFailures")
  void searchReturns503WhenPassageRetrievalFails(Exception failure) throws IOException {
    when(repository.getCanonicalText(file)).thenReturn(TEXT);
    enableEmbeddings();
    when(vectors.requireChunkHitsByParent(file.getId().toString(), QUERY, 5, subject))
        .thenThrow(failure);

    final var error = assertThrows(ServiceUnavailableException.class, this::searchAsReader);
    assertEquals(503, error.getResponse().getStatus());
    assertEquals("File passage search is temporarily unavailable.", error.getMessage());
    assertSame(failure, error.getCause());
  }

  private static List<Exception> searchFailures() {
    return List.of(
        new IOException("invalid search response"),
        new UncheckedIOException(new IOException("chunk index unavailable")),
        new EmbeddingUnavailableException("embedding circuit is open"));
  }

  @Test
  void searchPropagatesProgrammingErrors() throws IOException {
    when(repository.getCanonicalText(file)).thenReturn(TEXT);
    enableEmbeddings();
    final var failure = new IllegalStateException("unexpected search state");
    when(vectors.requireChunkHitsByParent(file.getId().toString(), QUERY, 5, subject))
        .thenThrow(failure);

    assertSame(failure, assertThrows(IllegalStateException.class, this::searchAsReader));
  }

  private ContextFilePassages searchAsReader() {
    final ContextFilePassages result;
    try (var authorizer = mockStatic(DefaultAuthorizer.class)) {
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(subject);
      result = service.searchPassages(file, securityContext, QUERY, 5);
    }
    return result;
  }

  private void enableEmbeddings() {
    when(search.isVectorEmbeddingEnabled()).thenReturn(true);
    when(search.getVectorIndexService()).thenReturn(vectors);
  }

  private void assertReadIsNotFound(int index) {
    final var error =
        assertThrows(
            NotFoundException.class, () -> service.readPassage(file, securityContext, index));
    assertEquals(404, error.getResponse().getStatus());
  }

  private void assertSearchIsUnavailable() {
    final var error =
        assertThrows(
            ServiceUnavailableException.class,
            () -> service.searchPassages(file, securityContext, QUERY, 5));
    assertEquals(503, error.getResponse().getStatus());
    assertTrue(error.getMessage().contains("vector embeddings"));
  }
}
