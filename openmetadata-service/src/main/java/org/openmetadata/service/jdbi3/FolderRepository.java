package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.drive.ContextFileResource;
import org.openmetadata.service.resources.drive.FolderResource;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

@Repository
public class FolderRepository extends EntityRepository<Folder> {
  public static final String FOLDER_ENTITY = "folder";

  public FolderRepository(Jdbi jdbi) {
    super(
        FolderResource.COLLECTION_PATH,
        FOLDER_ENTITY,
        Folder.class,
        jdbi.onDemand(CollectionDAO.class).folderDAO(),
        "",
        "");
    supportsSearch = true;
    // NOTE: SearchIndexFactory registration handled by OpenMetadata core
    // A registered fetcher, so the search write path can load the count on its own.
    fieldFetchers.put("childrenCount", this::fetchAndSetChildrenCount);
  }

  @Override
  public void setFields(
      Folder folder, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    folder.setParent(fields.contains("parent") ? getParentFolder(folder) : folder.getParent());
    folder.setChildren(
        fields.contains("children") ? getChildFolders(folder) : folder.getChildren());
    if (fields.contains("childrenCount")) {
      folder.setChildrenCount(countChildren(folder.getId()));
    }
  }

  @Override
  public void clearFields(Folder folder, EntityUtil.Fields fields) {
    folder.setParent(fields.contains("parent") ? folder.getParent() : null);
    folder.setChildren(fields.contains("children") ? folder.getChildren() : null);
    if (!fields.contains("childrenCount")) {
      folder.setChildrenCount(null);
    }
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<Folder> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }

    // The parent folder is also what a folder inherits its domain from, so a domains read loads it.
    if (fields.contains("parent") || fields.contains(Entity.FIELD_DOMAINS)) {
      var parentMap = batchFetchFromIdsAndRelationSingleRelation(entities, Relationship.CONTAINS);
      entities.forEach(folder -> folder.setParent(parentMap.get(folder.getId())));
    }

    if (fields.contains("children")) {
      var childrenMap = batchFetchToIdsOneToMany(entities, Relationship.CONTAINS, FOLDER_ENTITY);
      entities.forEach(
          folder -> folder.setChildren(childrenMap.getOrDefault(folder.getId(), List.of())));
    }

    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    entities.forEach(entity -> clearFieldsInternal(entity, fields));
  }

  private void fetchAndSetChildrenCount(List<Folder> entities, EntityUtil.Fields fields) {
    if (!fields.contains("childrenCount") || entities.isEmpty()) {
      return;
    }
    List<String> ids = entities.stream().map(f -> f.getId().toString()).toList();
    Map<UUID, Integer> countMap =
        daoCollection
            .relationshipDAO()
            .countNonDeletedChildFilesBatch(
                ids,
                FOLDER_ENTITY,
                Relationship.CONTAINS.ordinal(),
                ContextFileRepository.CONTEXT_FILE_ENTITY)
            .stream()
            .collect(
                Collectors.toMap(
                    CollectionDAO.EntityRelationshipCount::getId,
                    CollectionDAO.EntityRelationshipCount::getCount));
    entities.forEach(folder -> folder.setChildrenCount(countMap.getOrDefault(folder.getId(), 0)));
  }

  private int countChildren(UUID folderId) {
    return daoCollection
        .relationshipDAO()
        .countNonDeletedChildFiles(
            folderId,
            FOLDER_ENTITY,
            Relationship.CONTAINS.ordinal(),
            ContextFileRepository.CONTEXT_FILE_ENTITY);
  }

  /**
   * A folder with no domain of its own takes its parent folder's; owners are not inherited
   * (ADR:2026-12-08-documents-inherit-their-folders-domain).
   */
  @Override
  protected EntityReference getParentReference(Folder folder) {
    return folder.getParent();
  }

  @Override
  public EntityInterface<?> getParentEntity(Folder folder, String fields) {
    EntityReference parent =
        folder.getParent() != null ? folder.getParent() : getParentFolder(folder);
    return parent == null ? null : Entity.getEntity(parent, fields, Include.ALL);
  }

  @Override
  protected String getInheritableFields(String parentEntityType) {
    return Entity.FIELD_DOMAINS;
  }

  @Override
  protected boolean requiresParentForInheritance(Folder folder, EntityUtil.Fields fields) {
    return fields.contains(Entity.FIELD_DOMAINS) && nullOrEmpty(folder.getDomains());
  }

  @Override
  protected void applyInheritance(
      Folder folder, EntityUtil.Fields fields, EntityInterface<?> parent) {
    inheritDomains(folder, fields, parent);
  }

  /** Sub-folders that inherit the domain through each other; one with its own domain ends a branch. */
  @Override
  public List<EntityReference> getDomainInheritingDescendants(UUID id) {
    List<EntityReference> descendants = new ArrayList<>();
    Set<UUID> seen = new HashSet<>(List.of(id));
    List<UUID> level = List.of(id);
    while (!level.isEmpty()) {
      List<Folder> inheriting =
          childFolders(level).stream()
              .filter(folder -> seen.add(folder.getId()) && inheritsItsDomain(folder))
              .toList();
      inheriting.forEach(folder -> descendants.add(folder.getEntityReference()));
      level = inheriting.stream().map(Folder::getId).toList();
    }
    return descendants;
  }

  private List<Folder> childFolders(List<UUID> parentIds) {
    List<UUID> childIds =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                parentIds.stream().map(UUID::toString).toList(),
                Relationship.CONTAINS.ordinal(),
                FOLDER_ENTITY,
                FOLDER_ENTITY)
            .stream()
            .map(edge -> UUID.fromString(edge.getToId()))
            .distinct()
            .toList();
    return childIds.isEmpty()
        ? List.of()
        : get(null, childIds, getFields(Entity.FIELD_DOMAINS), Include.ALL);
  }

  private static boolean inheritsItsDomain(Folder folder) {
    return listOrEmpty(folder.getDomains()).stream()
        .allMatch(domain -> Boolean.TRUE.equals(domain.getInherited()));
  }

  /**
   * A folder's domain reaches its files' search entries, as it does their reads; its owners do not
   * (ADR:2026-12-08-documents-inherit-their-folders-domain).
   */
  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    return super.getSearchPropagationDescriptors().stream()
        .map(
            descriptor ->
                Entity.FIELD_OWNERS.equals(descriptor.fieldName())
                    ? descriptor.skipping(ContextFileRepository.CONTEXT_FILE_ENTITY)
                    : descriptor)
        .toList();
  }

  /** A top-level folder's FQN is its bare name, dots included. */
  @Override
  protected boolean nestsUnderUnrelatedFqns() {
    return true;
  }

  @Override
  public void setFullyQualifiedName(Folder folder) {
    if (folder.getParent() == null) {
      folder.setFullyQualifiedName(folder.getName());
    } else {
      Folder parentFolder =
          Entity.getEntity(FOLDER_ENTITY, folder.getParent().getId(), "", Include.ALL);
      folder.setFullyQualifiedName(
          FullyQualifiedName.add(parentFolder.getFullyQualifiedName(), folder.getName()));
    }
  }

  @Override
  public void prepare(Folder folder, boolean update) {
    // Resolve parent folder reference if provided
    if (folder.getParent() != null) {
      Folder parent = Entity.getEntity(folder.getParent(), "", Include.NON_DELETED);
      folder.setParent(parent.getEntityReference());
    }
  }

  @Override
  public void storeEntity(Folder folder, boolean update) {
    EntityReference parent = folder.getParent();
    List<EntityReference> children = folder.getChildren();
    folder.withParent(null).withChildren(null);
    store(folder, update);
    folder.withParent(parent).withChildren(children);
  }

  @Override
  public void storeRelationships(Folder folder) {
    if (folder.getParent() != null) {
      addRelationship(
          folder.getParent().getId(),
          folder.getId(),
          FOLDER_ENTITY,
          FOLDER_ENTITY,
          Relationship.CONTAINS);
    }
  }

  @Override
  public EntityUpdater getUpdater(
      Folder original, Folder updated, Operation operation, ChangeSource source) {
    return new FolderUpdater(original, updated, operation);
  }

  private EntityReference getParentFolder(Folder folder) {
    return getFromEntityRef(folder.getId(), Relationship.CONTAINS, FOLDER_ENTITY, false);
  }

  private List<EntityReference> getChildFolders(Folder folder) {
    return findTo(folder.getId(), FOLDER_ENTITY, Relationship.CONTAINS, FOLDER_ENTITY);
  }

  @SuppressWarnings("unchecked")
  public List<Folder> getChildFolderEntities(Folder folder) {
    List<UUID> childIds = getChildFolders(folder).stream().map(EntityReference::getId).toList();
    if (childIds.isEmpty()) {
      return List.of();
    }
    return get(null, childIds, getFields(FolderResource.FIELDS), Include.NON_DELETED).stream()
        .sorted(Comparator.comparing(Folder::getName))
        .toList();
  }

  @SuppressWarnings("unchecked")
  public List<ContextFile> getChildFileEntities(Folder folder) {
    List<UUID> childIds =
        findTo(
                folder.getId(),
                FOLDER_ENTITY,
                Relationship.CONTAINS,
                ContextFileRepository.CONTEXT_FILE_ENTITY)
            .stream()
            .map(EntityReference::getId)
            .toList();
    if (childIds.isEmpty()) {
      return List.of();
    }
    ContextFileRepository fileRepo =
        (ContextFileRepository)
            Entity.getEntityRepository(ContextFileRepository.CONTEXT_FILE_ENTITY);
    return fileRepo
        .get(
            null,
            childIds,
            fileRepo.getFields(ContextFileResource.FOLDER_CONTENT_FIELDS),
            Include.NON_DELETED)
        .stream()
        .sorted(Comparator.comparing(ContextFile::getName))
        .toList();
  }

  public class FolderUpdater extends EntityUpdater {
    public FolderUpdater(Folder original, Folder updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      recordChange("icon", original.getIcon(), updated.getIcon());
      recordChange("color", original.getColor(), updated.getColor());
    }
  }
}
