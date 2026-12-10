/*
 *  Copyright 2022 Collate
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
package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DISPLAY_NAME;
import static org.openmetadata.service.Entity.FIELD_STYLE;
import static org.openmetadata.service.Entity.INGESTION_PIPELINE;
import static org.openmetadata.service.exception.CatalogExceptionMessage.csvNotSupported;
import static org.openmetadata.service.util.EntityUtil.objectMatch;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceConnectionEntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.services.ServiceAttributes;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.connections.TestConnectionResult;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheInvalidationPubSub;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.secrets.SecretMapOwnership;
import org.openmetadata.service.secrets.SecretMapOwnership.WriteContext;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.SecretsUtil;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.security.policyevaluator.PolicyConditionUpdater;
import org.openmetadata.service.security.policyevaluator.ServiceAttributeResolver;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.PostCommitActionQueue;

@Slf4j
public abstract class ServiceEntityRepository<
        T extends ServiceEntityInterface, S extends ServiceConnectionEntityInterface>
    extends EntityRepository<T> {
  private static final String PIPELINES_FIELD = "pipelines";
  private static final String CONNECTION_FIELD = "connection";
  private static final String SERVICE_ATTRIBUTES_FIELD = "serviceAttributes";

  @Getter private final Class<S> serviceConnectionClass;
  @Getter private final ServiceType serviceType;

  protected ServiceEntityRepository(
      String collectionPath,
      String service,
      EntityDAO<T> entityDAO,
      Class<S> serviceConnectionClass,
      String updateFields,
      ServiceType serviceType) {
    super(collectionPath, service, entityDAO.getEntityClass(), entityDAO, "", updateFields);
    this.serviceConnectionClass = serviceConnectionClass;
    this.serviceType = serviceType;
    quoteFqn = true;
  }

  /**
   * A service without a CSV of its own exports the assets below it in the layout every such service
   * shares ({@link ServiceAssetsCsv}). A service type that owns no assets has no CSV.
   */
  @Override
  public List<String> getCsvKeyHeaders(boolean recursive) {
    return CSV_HIERARCHY_KEYS;
  }

  @Override
  public String exportToCsv(
      String name, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    return assetsCsv(name, user).exportAssets(user, callback);
  }

  @Override
  public Map<String, Set<String>> getCsvUpdatableHeadersByRowType() {
    return ServiceAssetsCsv.UPDATABLE_HEADERS_BY_ROW_TYPE;
  }

  @Override
  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      CsvImportProgressCallback callback)
      throws IOException {
    return assetsCsv(name, user).importCsv(csv, dryRun, callback);
  }

  private ServiceAssetsCsv assetsCsv(String name, String user) {
    if (!ServiceAssetsCsv.hasAssetCsv(entityType)) {
      throw new IllegalArgumentException(csvNotSupported(entityType));
    }
    return new ServiceAssetsCsv(
        entityType, getByName(null, name, EntityUtil.Fields.EMPTY_FIELDS), user);
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    List<PropagationDescriptor> descriptors = new ArrayList<>();
    for (PropagationDescriptor desc : super.getSearchPropagationDescriptors()) {
      if (!desc.fieldName().equals(FIELD_DISPLAY_NAME)) {
        descriptors.add(desc);
      }
    }
    descriptors.add(
        new PropagationDescriptor(
            FIELD_DISPLAY_NAME,
            PropagationDescriptor.PropagationType.NESTED_FIELD,
            "service.displayName"));
    if (supportsStyle) {
      descriptors.add(
          new PropagationDescriptor(
              FIELD_STYLE, PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    }
    // Keeps the search index in step with the read-time tag inheritance in EntityRepository. This
    // cascade carries the service's OWN tags into child documents and inheritance re-derives the
    // same labels on read, so both halves have to move together or Explore and
    // GET /{entity}/{id} disagree about an asset's tags.
    if (supportsTags) {
      descriptors.add(
          new PropagationDescriptor(
              Entity.FIELD_TAGS, PropagationDescriptor.PropagationType.TAG_LABEL_LIST, null));
    }
    return descriptors;
  }

  // The updater keeps both when a PUT leaves them out, so the approval gate must not stage that
  // PUT as clearing them
  // (ADR:2026-11-13-a-put-that-omits-a-service-connection-keeps-the-stored-one).
  @Override
  public Set<String> getFieldsKeptByPut() {
    Set<String> kept = new HashSet<>(super.getFieldsKeptByPut());
    kept.add(CONNECTION_FIELD);
    kept.add(SERVICE_ATTRIBUTES_FIELD);
    return Set.copyOf(kept);
  }

  @Override
  public void setFields(T entity, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    entity.setPipelines(fields.contains(PIPELINES_FIELD) ? getIngestionPipelines(entity) : null);
  }

  @Override
  public void clearFields(T entity, EntityUtil.Fields fields) {
    if (!fields.contains(PIPELINES_FIELD)) {
      entity.setPipelines(null);
    }
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<T> entities) {
    if (nullOrEmpty(entities)) {
      return;
    }
    fetchAndSetPipelines(entities, fields);
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    for (T entity : entities) {
      clearFieldsInternal(entity, fields);
    }
  }

  private void fetchAndSetPipelines(List<T> services, EntityUtil.Fields fields) {
    if (!fields.contains(PIPELINES_FIELD)) {
      return;
    }
    Map<UUID, List<EntityReference>> pipelinesMap = batchFetchPipelines(services);
    for (T service : services) {
      service.setPipelines(pipelinesMap.getOrDefault(service.getId(), new ArrayList<>()));
    }
  }

  private Map<UUID, List<EntityReference>> batchFetchPipelines(List<T> services) {
    Map<UUID, List<EntityReference>> pipelinesMap = new HashMap<>();
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                entityListToStrings(services),
                Relationship.CONTAINS.ordinal(),
                INGESTION_PIPELINE,
                Include.NON_DELETED);
    Map<UUID, EntityReference> pipelineRefs = batchFetchPipelineRefs(records);
    for (CollectionDAO.EntityRelationshipObject record : records) {
      UUID serviceId = UUID.fromString(record.getFromId());
      EntityReference ref = pipelineRefs.get(UUID.fromString(record.getToId()));
      if (ref != null) {
        pipelinesMap.computeIfAbsent(serviceId, id -> new ArrayList<>()).add(ref);
      }
    }
    return pipelinesMap;
  }

  private Map<UUID, EntityReference> batchFetchPipelineRefs(
      List<CollectionDAO.EntityRelationshipObject> records) {
    List<UUID> pipelineIds =
        records.stream().map(record -> UUID.fromString(record.getToId())).distinct().toList();
    return Entity.getEntityReferencesByIds(INGESTION_PIPELINE, pipelineIds, Include.NON_DELETED)
        .stream()
        .collect(Collectors.toMap(EntityReference::getId, ref -> ref, (left, right) -> left));
  }

  @Override
  public void prepare(T service, boolean update) {
    if (service.getConnection() != null) {
      Object config =
          SecretsManagerFactory.getSecretsManager()
              .prepareServiceConnectionConfig(
                  service.getConnection().getConfig(),
                  service.getServiceType().value(),
                  service.getName(),
                  serviceType);
      SecretsUtil.validateSslConfig(config, service.getServiceType().value());
      service.getConnection().setConfig(config);
    }
  }

  @Override
  protected T restorePatchSecrets(T original, T updated) {
    if (updated.getConnection() != null) {
      Object storedConfig =
          original.getConnection() == null ? null : original.getConnection().getConfig();
      Object restoredConfig =
          EntityMaskerFactory.getEntityMasker()
              .unmaskServiceConnectionConfig(
                  updated.getConnection().getConfig(),
                  storedConfig,
                  updated.getServiceType().value(),
                  serviceType);
      updated.getConnection().setConfig(restoredConfig);
    }
    return updated;
  }

  @Override
  public void storeEntity(T service, boolean update) {
    store(service, update);
  }

  // ADR:2026-10-29-service-connection-secrets-are-written-only-during-storage
  @Override
  protected void store(T service, boolean update, Double expectedVersion) {
    writeWithSecretOwnership(
        List.of(service),
        update,
        originals -> {
          encryptConnection(service, originals.getFirst());
          super.store(service, update, expectedVersion);
        });
  }

  @Override
  protected void storeMany(List<T> services) {
    writeWithSecretOwnership(
        services,
        false,
        originals -> {
          for (int i = 0; i < services.size(); i++) {
            encryptConnection(services.get(i), originals.get(i));
          }
          super.storeMany(services);
        });
  }

  @Override
  protected void updateMany(List<T> services) {
    writeWithSecretOwnership(
        services,
        true,
        originals -> {
          for (int i = 0; i < services.size(); i++) {
            encryptConnection(services.get(i), originals.get(i));
          }
          super.updateMany(services);
        });
  }

  private SecretInventory secretInventory(SecretsManager manager, T entity) {
    return manager.secretInventory(entity, serviceType);
  }

  private void writeWithSecretOwnership(
      List<T> entities, boolean update, Consumer<List<WriteContext<T>>> write) {
    SecretsManager manager = SecretsManagerFactory.getSecretsManager();
    if (manager == null || manager.getSecretsManagerProvider() == SecretsManagerProvider.DB) {
      write.accept(Collections.nCopies(entities.size(), null));
      return;
    }
    executeInTransaction(
        () -> {
          SecretMapOwnership ownership =
              new SecretMapOwnership(daoCollection.entityExtensionDAO(), manager);
          ownership.lock();
          List<T> originalEntities =
              entities.stream()
                  .map(entity -> update ? lockStoredForSecretWrite(entity) : null)
                  .toList();
          final List<String> roots = new ArrayList<>(entities.size());
          for (int i = 0; i < entities.size(); i++) {
            roots.add(
                manager.validateServiceSecretWrite(
                    entities.get(i), originalEntities.get(i), serviceType));
          }
          List<SecretInventory> originals =
              originalEntities.stream()
                  .map(original -> original == null ? null : secretInventory(manager, original))
                  .toList();
          SecretMapOwnership.preserveWriteInputs(daoCollection, entities);
          List<WriteContext<T>> contexts = new ArrayList<>(entities.size());
          for (int i = 0; i < entities.size(); i++) {
            contexts.add(
                ownership.forWrite(
                    daoCollection, entities.get(i).getId(), roots.get(i), originalEntities.get(i)));
          }
          write.accept(contexts);
          for (int i = 0; i < entities.size(); i++) {
            T entity = entities.get(i);
            ownership.recordWrite(
                entity.getId(),
                originals.get(i),
                secretInventory(manager, entity),
                contexts.get(i));
            String root = roots.get(i);
            PostCommitActionQueue.runOrDefer(() -> cleanOwnedSecrets(manager, root));
          }
          return null;
        });
  }

  private T lockStoredForSecretWrite(T entity) {
    String stored = dao.findJsonByIdForUpdate(entity.getId(), Include.ALL);
    if (stored == null) {
      throw EntityNotFoundException.byId(entity.getId().toString());
    }
    return JsonUtils.readValue(stored, entityClass);
  }

  private void cleanOwnedSecrets(SecretsManager manager, String root) {
    executeInTransaction(
        () -> {
          SecretMapOwnership ownership =
              new SecretMapOwnership(daoCollection.entityExtensionDAO(), manager);
          ownership.lock();
          ownership.clean(root);
          return null;
        });
  }

  private void scheduleSecretDeletion(T entity) {
    SecretsManager manager = SecretsManagerFactory.getSecretsManager();
    if (manager == null || manager.getSecretsManagerProvider() == SecretsManagerProvider.DB) {
      return;
    }
    SecretInventory deleted = secretInventory(manager, entity);
    PostCommitActionQueue.runOrDefer(
        () -> {
          executeInTransaction(
              () -> {
                SecretMapOwnership ownership =
                    new SecretMapOwnership(daoCollection.entityExtensionDAO(), manager);
                ownership.lock();
                ownership.removeOwner(entity.getId(), deleted);
                return null;
              });
          cleanOwnedSecrets(manager, deleted.root());
        });
  }

  private void encryptConnection(T service, WriteContext<T> context) {
    if (service.getConnection() != null) {
      SecretsManager manager = SecretsManagerFactory.getSecretsManager();
      Object config = service.getConnection().getConfig();
      String connectionType = service.getServiceType().value();
      if (context == null) {
        service
            .getConnection()
            .setConfig(
                manager.encryptServiceConnectionConfig(
                    config, connectionType, service.getName(), serviceType));
        return;
      }
      T original = context.original();
      Object originalConfig =
          original != null && original.getConnection() != null
              ? original.getConnection().getConfig()
              : null;
      service
          .getConnection()
          .setConfig(
              manager.encryptServiceConnectionConfigForWrite(
                  config,
                  connectionType,
                  service.getName(),
                  serviceType,
                  context.withOriginal(originalConfig)));
    }
  }

  @Override
  public void storeRelationships(T service) {
    addIngestionRunnerRelationship(service);
  }

  private void addIngestionRunnerRelationship(T service) {
    if (service.getIngestionRunner() != null) {
      addRelationship(
          service.getId(),
          service.getIngestionRunner().getId(),
          entityType,
          service.getIngestionRunner().getType(),
          Relationship.USES);
    }
  }

  public T addTestConnectionResult(UUID serviceId, TestConnectionResult testConnectionResult) {
    T service = find(serviceId, Include.NON_DELETED);
    service.setTestConnectionResult(testConnectionResult);
    dao.update(serviceId, service.getFullyQualifiedName(), JsonUtils.pojoToJson(service));
    // Direct dao.update skips invalidateCachesAfterStore, so the next read would serve the
    // pre-test-connection JSON from cache. Drop every cached variant for this service.
    EntityRepository.invalidateCacheForEntity(
        entityType, serviceId, service.getFullyQualifiedName());
    return service;
  }

  /** Remove the secrets from the secret manager only on hard delete */
  @Override
  protected void postDelete(T service, boolean hardDelete) {
    if (hardDelete) {
      scheduleSecretDeletion(service);
    }
    super.postDelete(service, hardDelete);
    invalidateServiceAttributes(service);
    // A hard-deleted service takes its assets with it, so a matchAnyServiceName call naming it
    // can match nothing; it is rewritten to false so a later service reusing the name does not
    // inherit the rule. Only on hard delete: a soft-deleted service still resolves (the snapshot
    // reads Include.ALL) and so still hides its assets, and rewriting the condition would not
    // survive a restore.
    if (hardDelete && !anotherServiceGoesByName(service.getName(), service.getId())) {
      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.removeFromCondition(
                  condition, service.getName(), PolicyConditionUpdater.SERVICE_FUNCTIONS));
    }
  }

  /*
   * The tag and name reverse index behind the matchAnyService* policy conditions is rebuilt after
   * any service write rather than only when tags or the name actually change. Services are written
   * rarely and a rebuild is one pass over them, so paying for it on every write is cheaper than the
   * class of bug where a change slips past a narrower trigger and a Deny rule quietly stops
   * matching until the snapshot TTL expires.
   */

  /**
   * Drops the service-attribute snapshot on this pod and tells the others to do the same.
   *
   * <p>{@code ServiceAttributeResolver.invalidate()} only reaches this JVM. Without the broadcast,
   * a peer keeps resolving {@code matchAnyServiceTag} and friends from the snapshot it already
   * holds -- and keeps returning the same {@code generation()}, so the caches keyed on it do not
   * turn over -- so a service tagged to hide its assets stays visible there for up to the
   * resolver's refresh interval. {@code postUpdate} and {@code postDelete} do not go through the
   * {@code invalidateCacheForEntity} fan-out, which is why the publish is explicit here; the
   * subscriber on each pod runs the registered invalidator. No-op when caching is not configured,
   * leaving the refresh interval as the bound, exactly as before.
   */
  private void invalidateServiceAttributes(T service) {
    ServiceAttributeResolver.invalidate();
    CacheInvalidationPubSub pubsub = CacheBundle.getCacheInvalidationPubSub();
    if (pubsub != null) {
      pubsub.publish(
          entityType, service.getId(), service.getFullyQualifiedName(), "serviceAttributes");
    }
  }

  @Override
  protected void postCreate(T service) {
    super.postCreate(service);
    invalidateServiceAttributes(service);
  }

  @Override
  protected void postUpdate(T original, T updated) {
    super.postUpdate(original, updated);
    invalidateServiceAttributes(updated);
    if (!original.getName().equals(updated.getName())
        && !anotherServiceGoesByName(original.getName(), updated.getId())) {
      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.renameInCondition(
                  condition,
                  original.getName(),
                  updated.getName(),
                  PolicyConditionUpdater.SERVICE_FUNCTIONS));
    }
  }

  /**
   * True when some other service — of any type — still answers to {@code name}.
   *
   * <p>A {@code matchAnyServiceName} argument is a bare name, and names are unique only within a
   * service type: a databaseService and a dashboardService can both be called {@code prod}, and a
   * rule naming {@code prod} covers both. Rewriting that argument on behalf of one of them would
   * retarget the rule away from the other, and removing it on hard delete would drop the other from
   * the rule entirely — either way a Deny silently stops hiding assets it was written to hide. So
   * the condition is only maintained once no other service can still be meant by the name.
   */
  private boolean anotherServiceGoesByName(String name, UUID excludedServiceId) {
    for (String serviceEntityType : Entity.getServiceEntityTypes()) {
      if (!Entity.hasEntityRepository(serviceEntityType)) {
        continue;
      }
      if (serviceWithNameExists(serviceEntityType, name, excludedServiceId)) {
        LOG.info(
            "Leaving matchAnyServiceName('{}') conditions alone: a {} still goes by that name",
            name,
            serviceEntityType);
        return true;
      }
    }
    return false;
  }

  private boolean serviceWithNameExists(
      String serviceEntityType, String name, UUID excludedServiceId) {
    try {
      EntityInterface<?> other =
          Entity.getEntityByName(serviceEntityType, name, "", Include.NON_DELETED);
      return !other.getId().equals(excludedServiceId);
    } catch (EntityNotFoundException e) {
      return false;
    }
  }

  @Override
  protected void postUpdate(T updated) {
    super.postUpdate(updated);
    invalidateServiceAttributes(updated);
  }

  @Override
  public EntityRepository<T>.EntityUpdater getUpdater(
      T original, T updated, Operation operation, ChangeSource changeSource) {
    return new ServiceUpdater(original, updated, operation);
  }

  public class ServiceUpdater extends EntityUpdater {

    public ServiceUpdater(T original, T updated, Operation operation) {
      super(original, updated, operation);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(CONNECTION_FIELD, this::updateConnection);
      compareAndUpdate("ingestionRunner", this::updateIngestionRunner);
      compareAndUpdate(SERVICE_ATTRIBUTES_FIELD, this::updateServiceAttributes);
    }

    /**
     * {@code serviceAttributes} is a plain inline object, so recording the change is all that is
     * needed for it to persist and appear in the change description. A PUT that omits the field
     * preserves any admin-set value instead of wiping it, mirroring the PUT guard on style and
     * extension; send an explicit non-null {@link ServiceAttributes} (or a PATCH) to clear it.
     */
    private void updateServiceAttributes() {
      ServiceAttributes updatedAttributes = updated.getServiceAttributes();
      if (operation == Operation.PUT && updatedAttributes == null) {
        updated.setServiceAttributes(original.getServiceAttributes());
        return;
      }
      recordChange("serviceAttributes", original.getServiceAttributes(), updatedAttributes);
    }

    private void updateConnection() {
      // A PUT that omits the connection keeps the stored one; only a PATCH clears it. Omitting it
      // would otherwise delete the credentials, vault entries included
      // (ADR:2026-11-13-a-put-that-omits-a-service-connection-keeps-the-stored-one).
      if (operation == Operation.PUT
          && updated.getConnection() == null
          && original.getConnection() != null) {
        keepStoredConnection();
        return;
      }
      ServiceConnectionEntityInterface origConn = original.getConnection();
      ServiceConnectionEntityInterface updatedConn = updated.getConnection();
      if (!CommonUtil.nullOrEmpty(updatedConn)) {
        // We check if the updatedConn is null or empty
        String origJson = JsonUtils.pojoToJson(origConn);
        String updatedJson = JsonUtils.pojoToJson(updatedConn);
        S decryptedOrigConn = JsonUtils.readValue(origJson, serviceConnectionClass);
        S decryptedUpdatedConn = JsonUtils.readValue(updatedJson, serviceConnectionClass);
        SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
        if (!CommonUtil.nullOrEmpty(decryptedOrigConn)) {
          // Only decrypt the original connection if it is not null or empty
          decryptedOrigConn.setConfig(
              secretsManager.decryptServiceConnectionConfig(
                  decryptedOrigConn.getConfig(), original.getServiceType().value(), serviceType));
        }

        decryptedUpdatedConn.setConfig(
            secretsManager.decryptServiceConnectionConfig(
                decryptedUpdatedConn.getConfig(), updated.getServiceType().value(), serviceType));
        // we don't want save connection config details in our database
        if (CommonUtil.nullOrEmpty(decryptedOrigConn)
                && !CommonUtil.nullOrEmpty(decryptedUpdatedConn)
            || !objectMatch.test(decryptedOrigConn, decryptedUpdatedConn)) {

          // if Original connection is null or empty and updated connection is not null or empty
          // or if the connection details are different

          recordChange("connection", "old-encrypted-value", "new-encrypted-value", true);
        }
      }
    }

    /**
     * Each generated service types its own connection setter, so the stored connection is copied
     * onto the update in place through its JSON form.
     */
    private void keepStoredConnection() {
      JsonUtils.overwriteFromTokenBuffer(
          updated, JsonUtils.toTokenBuffer(new StoredConnection(original.getConnection())));
    }

    private void updateIngestionRunner() {
      UUID originalAgentId =
          original.getIngestionRunner() != null ? original.getIngestionRunner().getId() : null;
      UUID updatedAgentId =
          updated.getIngestionRunner() != null ? updated.getIngestionRunner().getId() : null;
      if (!Objects.equals(originalAgentId, updatedAgentId)) {
        if (originalAgentId != null) {
          deleteRelationship(
              updated.getId(),
              entityType,
              originalAgentId,
              original.getIngestionRunner().getType(),
              Relationship.USES);
        }
        addIngestionRunnerRelationship(updated);
        recordChange("ingestionRunner", originalAgentId, updatedAgentId, true);
      }
    }
  }

  /** The {@code connection} field alone, to overwrite it on a service in place. */
  private record StoredConnection(ServiceConnectionEntityInterface connection) {}
}
