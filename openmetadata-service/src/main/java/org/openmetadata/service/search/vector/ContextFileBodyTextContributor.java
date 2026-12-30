package org.openmetadata.service.search.vector;

import java.util.function.Supplier;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.search.vector.VectorDocBuilder.BodyTextExtractor;

public final class ContextFileBodyTextContributor implements VectorBodyTextContributor {
  public static final ContextFileBodyTextContributor INSTANCE =
      new ContextFileBodyTextContributor(
          () -> (ContextFileRepository) Entity.getEntityRepository(Entity.CONTEXT_FILE));

  private final Supplier<ContextFileRepository> repository;

  ContextFileBodyTextContributor(Supplier<ContextFileRepository> repository) {
    this.repository = repository;
  }

  @Override
  public String entityType() {
    return Entity.CONTEXT_FILE;
  }

  @Override
  public BodyTextExtractor extractor() {
    return entity -> entity instanceof ContextFile file ? canonicalBody(file) : null;
  }

  private String canonicalBody(ContextFile file) {
    final String text = repository.get().getCanonicalText(file);
    return text.isBlank() ? "" : text;
  }
}
