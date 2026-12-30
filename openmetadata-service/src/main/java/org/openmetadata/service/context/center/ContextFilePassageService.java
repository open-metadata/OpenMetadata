package org.openmetadata.service.context.center;

import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.data.ContextFilePassage;
import org.openmetadata.schema.api.data.ContextFilePassages;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.resources.drive.ContextFileVisibility;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorIndexService.ChunkHit;
import org.openmetadata.service.search.vector.client.EmbeddingUnavailableException;
import org.openmetadata.service.search.vector.utils.TextChunkManager;

/** Search and read passages from a file already authorized for the caller. */
@Slf4j
public final class ContextFilePassageService {
  private static final String EMBEDDINGS_UNAVAILABLE =
      "File passage search requires vector embeddings, which are unavailable.";
  private static final String PASSAGE_SEARCH_UNAVAILABLE =
      "File passage search is temporarily unavailable.";
  private static final String PASSAGE_NOT_FOUND = "Passage %d was not found in file %s.";

  private final ContextFileRepository repository;
  private final Supplier<SearchRepository> searchRepository;

  public ContextFilePassageService(ContextFileRepository repository) {
    this(repository, Entity::getSearchRepository);
  }

  ContextFilePassageService(
      ContextFileRepository repository, Supplier<SearchRepository> searchRepository) {
    this.repository = repository;
    this.searchRepository = searchRepository;
  }

  public ContextFilePassages searchPassages(
      ContextFile file, SecurityContext securityContext, String query, int limit) {
    ContextFileVisibility.enforceVisibility(file, securityContext);
    final VectorIndexService vectors = requireVectorIndex();
    final List<String> chunks = currentChunks(file);
    final List<ContextFilePassage> passages;
    try {
      passages =
          chunks.isEmpty()
              ? List.of()
              : matchingPassages(
                  chunks,
                  vectors.requireChunkHitsByParent(
                      file.getId().toString(), query, limit, getSubjectContext(securityContext)));
    } catch (EmbeddingUnavailableException | IOException | UncheckedIOException e) {
      LOG.warn("Passage search failed for file {}", file.getId(), e);
      throw new ServiceUnavailableException(
          PASSAGE_SEARCH_UNAVAILABLE,
          Response.status(Response.Status.SERVICE_UNAVAILABLE).build(),
          e);
    }
    return response(file, chunks, passages);
  }

  public ContextFilePassages readPassage(
      ContextFile file, SecurityContext securityContext, int index) {
    ContextFileVisibility.enforceVisibility(file, securityContext);
    final List<String> chunks = currentChunks(file);
    if (!containsIndex(chunks, index)) {
      throw new NotFoundException(PASSAGE_NOT_FOUND.formatted(index, file.getId()));
    }
    return response(file, chunks, List.of(passage(chunks, index)));
  }

  /** The text agents read from a file; empty until its content has been processed. */
  public String readText(ContextFile file, SecurityContext securityContext) {
    ContextFileVisibility.enforceVisibility(file, securityContext);
    return repository.getCanonicalText(file);
  }

  private VectorIndexService requireVectorIndex() {
    final SearchRepository search = searchRepository.get();
    final VectorIndexService vectors =
        search != null && search.isVectorEmbeddingEnabled() ? search.getVectorIndexService() : null;
    if (vectors == null) {
      throw new ServiceUnavailableException(EMBEDDINGS_UNAVAILABLE);
    }
    return vectors;
  }

  private List<String> currentChunks(ContextFile file) {
    return TextChunkManager.chunk(repository.getCanonicalText(file)).stream()
        .filter(chunk -> !chunk.isBlank())
        .toList();
  }

  private static List<ContextFilePassage> matchingPassages(
      List<String> chunks, List<ChunkHit> hits) {
    return hits.stream()
        .filter(hit -> matchesChunk(chunks, hit))
        .map(hit -> passage(chunks, hit.chunkIndex()))
        .toList();
  }

  private static boolean matchesChunk(List<String> chunks, ChunkHit hit) {
    final int index = hit.chunkIndex();
    return containsIndex(chunks, index)
        && index < hit.chunkCount()
        && hit.textToLLMContext()
            .endsWith(VectorDocBuilder.chunkTextSuffix(chunks.get(index), index, hit.chunkCount()));
  }

  private static boolean containsIndex(List<String> chunks, int index) {
    return index >= 0 && index < chunks.size();
  }

  private static ContextFilePassage passage(List<String> chunks, int index) {
    return new ContextFilePassage().withIndex(index).withText(chunks.get(index));
  }

  private static ContextFilePassages response(
      ContextFile file, List<String> chunks, List<ContextFilePassage> passages) {
    return new ContextFilePassages()
        .withFileId(file.getId())
        .withFileName(file.getName())
        .withPassageCount(chunks.size())
        .withPassages(passages);
  }
}
