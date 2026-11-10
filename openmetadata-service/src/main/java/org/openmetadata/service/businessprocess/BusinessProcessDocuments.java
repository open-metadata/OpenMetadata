package org.openmetadata.service.businessprocess;

import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Optional;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Facts;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Result;

/** What the server keeps about a BPMN document beside its bytes. No database access. */
public final class BusinessProcessDocuments {
  public static final int MAX_WARNINGS = 20;
  public static final int MAX_TEXT_CHARS = 300;
  private static final char BYTE_ORDER_MARK = '﻿';

  private BusinessProcessDocuments() {}

  /** An upload hashed and read once, so no transaction is open while the XML is parsed. */
  public record Upload(byte[] bytes, String sha256, Result read) {
    public static Upload of(byte[] bytes) {
      return new Upload(bytes, DigestUtils.sha256Hex(bytes), BpmnDocumentReader.read(bytes));
    }
  }

  /**
   * The summary stored with a published document and copied into every version of the entity. Text
   * the document's author controls is cut, so one attribute cannot bloat each of those version
   * rows. {@code previous} is the document this one replaces, and {@code previousGraph} its graph,
   * absent when the reader cannot read it: what changed is then left out rather than guessed.
   */
  public static BusinessProcessDocumentSummary published(
      Upload upload,
      Parsed parsed,
      BusinessProcessDocumentSummary previous,
      Optional<BpmnGraph> previousGraph) {
    Facts facts = parsed.facts();
    return new BusinessProcessDocumentSummary()
        .withSha256(upload.sha256())
        .withSizeBytes(upload.bytes().length)
        .withEncoding(facts.encoding())
        .withExporter(cut(facts.exporter()))
        .withExporterVersion(cut(facts.exporterVersion()))
        .withHasDiagram(facts.hasDiagram())
        .withReaderVersion(BpmnDocumentReader.VERSION)
        .withWarningCount(parsed.warningCount())
        .withWarnings(
            parsed.warnings().stream()
                .limit(MAX_WARNINGS)
                .map(BusinessProcessDocuments::cut)
                .toList())
        .withRevision(nextRevision(previous))
        .withStepCount(parsed.graph().stepCount())
        .withChanges(
            previousGraph.map(graph -> BpmnGraphDiff.changes(graph, parsed.graph())).orElse(null));
  }

  private static int nextRevision(BusinessProcessDocumentSummary previous) {
    return previous == null || previous.getRevision() == null ? 1 : previous.getRevision() + 1;
  }

  public static BusinessProcessDraftSummary draft(
      Upload upload, Parsed parsed, String savedBy, long savedAt) {
    return new BusinessProcessDraftSummary()
        .withSha256(upload.sha256())
        .withSizeBytes(upload.bytes().length)
        .withStepCount(parsed.graph().stepCount())
        .withSavedAt(savedAt)
        .withSavedBy(savedBy)
        .withLinksChanged(false);
  }

  /**
   * The draft of a business process that has a published document and no saved draft: the
   * published document, as the last update of the entity left it.
   */
  public static BusinessProcessDraftSummary standIn(
      BusinessProcessDocumentSummary published, String updatedBy, long updatedAt) {
    return new BusinessProcessDraftSummary()
        .withSha256(published.getSha256())
        .withSizeBytes(published.getSizeBytes())
        .withStepCount(published.getStepCount())
        .withSavedAt(updatedAt)
        .withSavedBy(updatedBy)
        .withLinksChanged(false);
  }

  /** Derived from the two rows on every read, so it can never disagree with them. */
  public static BusinessProcessPublicationStatus status(
      BusinessProcessDocumentSummary published, BusinessProcessDraftSummary draft) {
    BusinessProcessPublicationStatus whenPublished =
        isPublishedDraft(published, draft)
            ? BusinessProcessPublicationStatus.PUBLISHED
            : BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES;
    return published == null ? BusinessProcessPublicationStatus.DRAFT : whenPublished;
  }

  /** True when publishing {@code draft} would change nothing: it has no edit the public lacks. */
  public static boolean isPublishedDraft(
      BusinessProcessDocumentSummary published, BusinessProcessDraftSummary draft) {
    return published != null
        && (draft == null
            || (draft.getSha256().equals(published.getSha256())
                && !Boolean.TRUE.equals(draft.getLinksChanged())));
  }

  /** The document as text, decoded by the encoding the reader found, without a byte order mark. */
  public static String text(byte[] bytes, String encoding) {
    String text = new String(bytes, charset(encoding));
    return !text.isEmpty() && text.charAt(0) == BYTE_ORDER_MARK ? text.substring(1) : text;
  }

  private static Charset charset(String encoding) {
    try {
      return Charset.forName(encoding);
    } catch (IllegalCharsetNameException | UnsupportedCharsetException unknown) {
      return StandardCharsets.UTF_8;
    }
  }

  static String cut(String text) {
    return cut(text, MAX_TEXT_CHARS);
  }

  /** The first {@code max} chars of {@code text}, one fewer when the cut would split a pair. */
  static String cut(String text, int max) {
    if (text == null || text.length() <= max) {
      return text;
    }
    return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
  }
}
