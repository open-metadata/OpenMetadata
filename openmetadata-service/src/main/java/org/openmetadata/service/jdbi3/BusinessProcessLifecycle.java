package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.data.BusinessProcessDraft;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.BpmnDocumentReader;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Rejected;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Result;
import org.openmetadata.service.businessprocess.BpmnGraph;
import org.openmetadata.service.businessprocess.BpmnValidator;
import org.openmetadata.service.businessprocess.BusinessProcessDocuments;
import org.openmetadata.service.businessprocess.BusinessProcessDocuments.Upload;
import org.openmetadata.service.businessprocess.ElementLinks;
import org.openmetadata.service.businessprocess.ElementLinks.Key;
import org.openmetadata.service.businessprocess.ElementLinks.Row;
import org.openmetadata.service.businessprocess.ElementLinks.Scope;
import org.openmetadata.service.businessprocess.ElementLinks.Target;
import org.openmetadata.service.cache.ListCountCache;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.BusinessProcessStore.DraftDocument;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil.PutResponse;

/**
 * The draft of a business process, its staged links and its publication. A draft save, a link edit
 * and a publish each take the entity's row lock as the first statement of their transaction and
 * compute everything after it. So the writers of one business process run one after the other, and
 * a hard delete, which takes the same lock, cannot remove rows between two of their statements.
 */
public final class BusinessProcessLifecycle {
  private static final String ANY_ETAG = "*";
  private static final int MAX_LISTED_ERRORS = 20;

  private final BusinessProcessRepository repository;
  private final BusinessProcessStore store;

  BusinessProcessLifecycle(BusinessProcessRepository repository, BusinessProcessStore store) {
    this.repository = repository;
    this.store = store;
  }

  /**
   * Who publishes, and the draft they saw: its sha256 and, when they name it, the revision of the
   * links they saw.
   */
  public record Publication(
      UriInfo uriInfo,
      UUID id,
      String ifMatch,
      Integer linksRevision,
      String publishedBy,
      String impersonatedBy) {}

  /** The links of the draft, with the revision of the draft's links they belong to. */
  public record DraftLinks(List<BusinessProcessElementLink> links, int revision) {}

  /**
   * What a business process holds, read under its lock. {@code draft} is the draft a writer works
   * on: the saved one, else the published document standing in for it, else null.
   */
  private record State(
      BusinessProcess process,
      BusinessProcessDocumentSummary published,
      BusinessProcessDraftSummary draft,
      boolean isDraftSaved) {
    UUID id() {
      return process.getId();
    }
  }

  /**
   * The draft with its validation issues and its text. A business process that was published and
   * has no saved draft answers with its published document; one that has neither has no draft. A
   * soft-deleted business process is still read, so its page shows what a restore brings back.
   */
  public BusinessProcessDraft draft(UUID id) {
    BusinessProcess process = repository.find(id, ALL);
    BusinessProcessDocumentSummary published = store.published(id);
    DraftDocument draft =
        store
            .savedDraft(id)
            .or(() -> standIn(process, published))
            .orElseThrow(
                () ->
                    EntityNotFoundException.byMessage(
                        "Business process '%s' has no draft"
                            .formatted(process.getFullyQualifiedName())));
    Parsed parsed = accepted(BpmnDocumentReader.read(draft.bytes()));
    return described(id, published, draft.summary(), parsed.graph())
        .withXml(BusinessProcessDocuments.text(draft.bytes(), parsed.facts().encoding()));
  }

  private Optional<DraftDocument> standIn(
      BusinessProcess process, BusinessProcessDocumentSummary published) {
    return Optional.ofNullable(published)
        .map(
            document ->
                new DraftDocument(
                    standInSummary(process, document),
                    store.content(process.getId(), document.getSha256())));
  }

  private static BusinessProcessDraftSummary standInSummary(
      BusinessProcess process, BusinessProcessDocumentSummary published) {
    return BusinessProcessDocuments.standIn(
        published, process.getUpdatedBy(), process.getUpdatedAt());
  }

  private BusinessProcessDraft described(
      UUID id,
      BusinessProcessDocumentSummary published,
      BusinessProcessDraftSummary draft,
      BpmnGraph graph) {
    return new BusinessProcessDraft()
        .withDraft(draft)
        .withPublicationStatus(BusinessProcessDocuments.status(published, draft))
        .withIssues(BpmnValidator.issues(graph, links(store.linkRows(id), graph, Scope.DRAFT)));
  }

  /**
   * The links of the draft, whoever may view the linked entity. The revision is read before the
   * rows: a link edit that lands in between leaves the caller a revision older than the links it
   * sees, so a publish that names it is refused instead of making public a link nobody showed it.
   */
  public DraftLinks draftLinks(UUID id) {
    int revision = linksRevision(store.draftSummary(id));
    return new DraftLinks(links(id, Scope.DRAFT), revision);
  }

  /** The links of one scope, whoever may view the linked entity. */
  public List<BusinessProcessElementLink> links(UUID id, Scope scope) {
    BusinessProcess process = repository.find(id, ALL);
    Map<Target, Row> rows = store.linkRows(process.getId());
    boolean isLinked = rows.values().stream().anyMatch(row -> !row.elementIds(scope).isEmpty());
    return isLinked ? links(rows, graph(id, scope), scope) : List.of();
  }

  private static List<BusinessProcessElementLink> links(
      Map<Target, Row> rows, BpmnGraph graph, Scope scope) {
    return ElementLinks.links(
        graph, rows, scope, BusinessProcessStore.references(rows.keySet(), ALL));
  }

  private BpmnGraph graph(UUID id, Scope scope) {
    Optional<byte[]> document =
        scope == Scope.DRAFT
            ? store.savedDraft(id).map(DraftDocument::bytes).or(() -> publishedBytes(id))
            : publishedBytes(id);
    return document.map(BusinessProcessLifecycle::graph).orElse(BpmnGraph.EMPTY);
  }

  private Optional<byte[]> publishedBytes(UUID id) {
    return Optional.ofNullable(store.published(id))
        .map(document -> store.content(id, document.getSha256()));
  }

  static BpmnGraph graph(byte[] document) {
    return accepted(BpmnDocumentReader.read(document)).graph();
  }

  private static Parsed accepted(Result read) {
    return switch (read) {
      case Parsed parsed -> parsed;
      case Rejected rejected -> throw new BadRequestException(
          "The document is not a BPMN 2.0 model the server can read: "
              + String.join("; ", rejected.errors()));
    };
  }

  /**
   * Stores {@code bytes} as the draft. The same bytes as the draft change nothing. Any other save
   * must name the draft it replaces in {@code ifMatch} and is refused when the reader rejects it.
   * The entity keeps its version and no change event is recorded.
   */
  public BusinessProcessDraft saveDraft(UUID id, byte[] bytes, String ifMatch, String savedBy) {
    // Hashed and parsed before the transaction, so the row lock is not held meanwhile.
    Upload upload = Upload.of(bytes);
    return repository.executeInTransaction(() -> saveDraft(locked(id), upload, ifMatch, savedBy));
  }

  private BusinessProcessDraft saveDraft(
      State state, Upload upload, String ifMatch, String savedBy) {
    boolean isSaved = state.draft() != null && state.draft().getSha256().equals(upload.sha256());
    if (!isSaved) {
      requireMatch(state.draft(), ifMatch);
    }
    Parsed parsed = accepted(upload.read());
    BusinessProcessDraftSummary draft =
        isSaved ? state.draft() : storeDraft(state, upload, parsed, savedBy);
    return described(state.id(), state.published(), draft, parsed.graph());
  }

  private BusinessProcessDraftSummary storeDraft(
      State state, Upload upload, Parsed parsed, String savedBy) {
    boolean linksChanged =
        state.draft() != null && Boolean.TRUE.equals(state.draft().getLinksChanged());
    BusinessProcessDraftSummary draft =
        BusinessProcessDocuments.draft(upload, parsed, savedBy, System.currentTimeMillis())
            .withLinksChanged(linksChanged)
            .withLinksRevision(linksRevision(state.draft()));
    store.saveDraft(state.id(), draft, upload.bytes());
    refreshSearch(state.process());
    return draft;
  }

  /**
   * Adds and removes links in the draft and returns every link the draft then has. A link that is
   * already there, or already gone, changes nothing, and a change that changes no link leaves the
   * links revision as it was. What is public stays until the next publish, so the entity keeps its
   * version and no change event is recorded.
   */
  public DraftLinks changeLinks(UUID id, BusinessProcessLinkChange change, String editedBy) {
    return repository.executeInTransaction(() -> changeLinks(locked(id), change, editedBy));
  }

  private DraftLinks changeLinks(State state, BusinessProcessLinkChange change, String editedBy) {
    byte[] draft = draftBytes(state);
    BpmnGraph graph = graph(draft);
    List<Key> adds = keys(change.getAdd());
    ElementLinks.validate(graph, adds);
    requireEntities(adds);
    Map<Target, Row> rows = new HashMap<>(store.linkRows(state.id()));
    Map<Target, Row> staged = ElementLinks.stage(rows, adds, keys(change.getRemove()));
    BusinessProcessDraftSummary edited = state.draft();
    if (!staged.isEmpty()) {
      staged.forEach((target, row) -> store.saveLinkRow(state.id(), target, row));
      rows.putAll(staged);
      edited = storeLinkEdit(state, draft, rows.values(), editedBy);
    }
    return new DraftLinks(links(rows, graph, Scope.DRAFT), linksRevision(edited));
  }

  private static List<Key> keys(List<BusinessProcessElementLink> links) {
    return listOrEmpty(links).stream().map(Key::of).toList();
  }

  /** A link is added only to an entity that exists and is not deleted. */
  private static void requireEntities(List<Key> adds) {
    Set<Target> targets = adds.stream().map(Key::target).collect(Collectors.toSet());
    Map<UUID, EntityReference> found = BusinessProcessStore.references(targets, NON_DELETED);
    targets.stream()
        .filter(target -> !found.containsKey(target.id()))
        .findFirst()
        .ifPresent(
            missing -> {
              throw EntityNotFoundException.byMessage(
                  CatalogExceptionMessage.entityNotFound(missing.type(), missing.id()));
            });
  }

  /**
   * A link edit is an edit of the draft: it names its editor, counts one more links revision, and
   * says whether the draft's links now differ from the published ones. A draft that so far was the
   * published document is saved.
   */
  private BusinessProcessDraftSummary storeLinkEdit(
      State state, byte[] draft, Collection<Row> rows, String editedBy) {
    BusinessProcessDraftSummary edited =
        state
            .draft()
            .withSavedBy(editedBy)
            .withSavedAt(System.currentTimeMillis())
            .withLinksChanged(rows.stream().anyMatch(Row::hasUnpublishedEdit))
            .withLinksRevision(linksRevision(state.draft()) + 1);
    if (state.isDraftSaved()) {
      store.saveDraftSummary(state.id(), edited);
    } else {
      store.saveDraft(state.id(), edited, draft);
    }
    refreshSearch(state.process());
    return edited;
  }

  /**
   * Makes the draft and its links public as a new version of the entity. A draft that is already
   * public changes nothing. A draft with validation errors is refused and nothing is written.
   */
  public PutResponse<BusinessProcess> publish(Publication publication) {
    return repository.executeInTransaction(() -> publish(locked(publication.id()), publication));
  }

  private PutResponse<BusinessProcess> publish(State state, Publication publication) {
    requireDraft(state);
    requireMatch(state.draft(), publication.ifMatch());
    requireLinksRevision(state.draft(), publication.linksRevision());
    // Hydrated before anything is written: the version this publish stores is diffed against it.
    BusinessProcess original =
        repository.setFieldsInternal(state.process(), repository.getPutFields());
    PutResponse<BusinessProcess> response =
        BusinessProcessDocuments.isPublishedDraft(state.published(), state.draft())
            ? repository.unchanged(publication.uriInfo(), original)
            : publishDraft(state, original, publication);
    response
        .getEntity()
        .withDraft(state.isDraftSaved() ? state.draft() : null)
        .withPublicationStatus(BusinessProcessPublicationStatus.PUBLISHED);
    return response;
  }

  private PutResponse<BusinessProcess> publishDraft(
      State state, BusinessProcess original, Publication publication) {
    Upload upload = Upload.of(draftBytes(state));
    Parsed parsed = accepted(upload.read());
    Map<Target, Row> rows = store.linkRows(state.id());
    requireNoErrors(
        BpmnValidator.errors(
            BpmnValidator.issues(parsed.graph(), links(rows, parsed.graph(), Scope.DRAFT))));
    store.publish(
        state.id(),
        BusinessProcessDocuments.published(
            upload, parsed, state.published(), publishedGraph(state)),
        upload.bytes());
    ElementLinks.published(rows, parsed.graph())
        .forEach((target, row) -> store.saveLinkRow(state.id(), target, row));
    if (Boolean.TRUE.equals(state.draft().getLinksChanged())) {
      store.saveDraftSummary(state.id(), state.draft().withLinksChanged(false));
    }
    if (state.published() == null) {
      // The first publish moves the business process from the draft list to the published one.
      PostCommitActionQueue.runOrDefer(() -> ListCountCache.invalidate(Entity.BUSINESS_PROCESS));
    }
    return repository.storePublishedVersion(
        publication.uriInfo(), original, publication.publishedBy(), publication.impersonatedBy());
  }

  /**
   * The graph of the document a publish replaces, which it is diffed against. A document an older
   * reader accepted and this one refuses has none, so a corrected draft can still replace it.
   */
  private Optional<BpmnGraph> publishedGraph(State state) {
    if (state.published() == null) {
      return Optional.of(BpmnGraph.EMPTY);
    }
    return switch (BpmnDocumentReader.read(
        store.content(state.id(), state.published().getSha256()))) {
      case Parsed parsed -> Optional.of(parsed.graph());
      case Rejected rejected -> Optional.empty();
    };
  }

  private static void requireNoErrors(List<String> errors) {
    if (!errors.isEmpty()) {
      throw new BadRequestException(
          "The draft cannot be published. Validation errors (%d): %s"
              .formatted(
                  errors.size(),
                  errors.stream().limit(MAX_LISTED_ERRORS).collect(Collectors.joining("; "))));
    }
  }

  /**
   * Has to be the first statement of the transaction: under MySQL's REPEATABLE READ a plain read
   * before it would fix a snapshot older than the lock, and the writer would compute from rows the
   * lock's previous holder has since replaced.
   */
  private State locked(UUID id) {
    EntityDAO<BusinessProcess> dao = repository.getDao();
    BusinessProcess process = dao.jsonToEntity(dao.findJsonByIdForUpdate(id, NON_DELETED), id);
    BusinessProcessDocumentSummary published = store.published(id);
    BusinessProcessDraftSummary saved = store.draftSummary(id);
    BusinessProcessDraftSummary standIn =
        published == null ? null : standInSummary(process, published);
    return new State(process, published, saved == null ? standIn : saved, saved != null);
  }

  private static void requireDraft(State state) {
    if (state.draft() == null) {
      throw new BadRequestException(
          "Business process '%s' has no draft".formatted(state.process().getFullyQualifiedName()));
    }
  }

  private byte[] draftBytes(State state) {
    requireDraft(state);
    return state.isDraftSaved()
        ? store.draftContent(state.id())
        : store.content(state.id(), state.published().getSha256());
  }

  private static void requireMatch(BusinessProcessDraftSummary draft, String ifMatch) {
    if (draft != null && (ifMatch == null || ANY_ETAG.equals(ifMatch))) {
      throw new ClientErrorException(
          "The business process already has a draft; send If-Match with the draft's sha256",
          Response.Status.PRECONDITION_REQUIRED);
    }
    if (ifMatch != null && (draft == null || !ifMatch.equals(draft.getSha256()))) {
      throw new PreconditionFailedException(
          draft == null
              ? "The business process has no draft, so If-Match cannot match"
              : "If-Match does not match the draft's sha256 '%s'".formatted(draft.getSha256()));
    }
  }

  /**
   * A publish that names a links revision makes public only the links its caller saw: once
   * another link edit counted a newer revision, it is refused.
   */
  private static void requireLinksRevision(BusinessProcessDraftSummary draft, Integer seen) {
    int current = linksRevision(draft);
    if (seen != null && seen != current) {
      throw new PreconditionFailedException(
          ("The links of the draft changed after linksRevision %d; they are at revision %d. "
                  + "Read the draft's links again before publishing them")
              .formatted(seen, current));
    }
  }

  private static int linksRevision(BusinessProcessDraftSummary draft) {
    return draft == null || draft.getLinksRevision() == null ? 0 : draft.getLinksRevision();
  }

  /** The search document carries the draft's state, which no entity update refreshes. */
  private void refreshSearch(BusinessProcess process) {
    repository.getSearchRepository().updateEntity(process.getEntityReference());
  }
}
