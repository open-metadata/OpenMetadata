package org.openmetadata.service.context.center;

import org.openmetadata.schema.api.data.ContextFilePassageSearchResponse;
import org.openmetadata.schema.api.data.ContextFileTextResponse;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.service.jdbi3.ContextFileRepository;

public final class ContextFileTextService {
  private final ContextFileRepository repository;

  public ContextFileTextService(ContextFileRepository repository) {
    this.repository = repository;
  }

  public ContextFilePassageSearchResponse searchPassages(
      ContextFile file, String query, int limit) {
    final String text = repository.getCanonicalText(file);
    return new ContextFilePassageSearchResponse()
        .withFileId(file.getId())
        .withFileName(file.getName())
        .withTotalChars(text.length())
        .withPassages(ContextFilePassageSearch.search(text, query, limit));
  }

  public ContextFileTextResponse readText(ContextFile file, int offset, int length) {
    return slice(file, repository.getCanonicalText(file), offset, length);
  }

  static ContextFileTextResponse slice(ContextFile file, String text, int offset, int length) {
    final int start = codePointBoundary(text, Math.min(offset, text.length()));
    final int end = codePointBoundary(text, start + Math.min(length, text.length() - start));
    return new ContextFileTextResponse()
        .withFileId(file.getId())
        .withFileName(file.getName())
        .withTotalChars(text.length())
        .withOffset(start)
        .withText(text.substring(start, end));
  }

  private static int codePointBoundary(String text, int index) {
    final boolean splitsPair =
        index > 0
            && index < text.length()
            && Character.isSurrogatePair(text.charAt(index - 1), text.charAt(index));
    return splitsPair ? index - 1 : index;
  }
}
