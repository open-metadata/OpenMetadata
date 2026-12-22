/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.secrets;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.jdbi3.ServiceEntityRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.WorkflowRepository;
import org.openmetadata.service.secrets.RepositorySecretHolder.Storage;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;

/** The entities OpenMetadata stores credentials for, backed by their repositories. */
final class SecretHolders {
  private SecretHolders() {}

  static List<SecretHolder> forDeployment(SecretsManager manager, Jdbi jdbi) {
    List<SecretHolder> holders = new ArrayList<>();
    for (ServiceType type : ServiceType.values()) {
      holders.add(
          service(
              manager,
              jdbi,
              type,
              (ServiceEntityRepository<?, ?>) Entity.getServiceEntityRepository(type)));
    }
    holders.add(pipelines(manager, jdbi));
    holders.add(workflows(manager, jdbi));
    holders.add(bots(manager, jdbi));
    return List.copyOf(holders);
  }

  private static <T extends ServiceEntityInterface> SecretHolder service(
      SecretsManager manager,
      Jdbi jdbi,
      ServiceType type,
      ServiceEntityRepository<T, ?> repository) {
    Storage<T> storage =
        new Storage<>(
            (service, namespace) -> Optional.of(manager.secretInventory(service, type, namespace)),
            service -> {},
            service -> repository.storeEntity(service, true),
            ownershipLock(manager, repository));
    return new RepositorySecretHolder<>(repository, jdbi, storage);
  }

  private static SecretHolder pipelines(SecretsManager manager, Jdbi jdbi) {
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    Storage<IngestionPipeline> storage =
        new Storage<>(
            (pipeline, namespace) -> Optional.of(manager.secretInventory(pipeline, namespace)),
            pipeline -> attachService(repository, pipeline),
            pipeline -> repository.storeEntity(pipeline, true),
            ownershipLock(manager, repository));
    return new RepositorySecretHolder<>(repository, jdbi, storage);
  }

  /** The storage JSON leaves the service out, but a storage-metadata pipeline needs it typed. */
  private static void attachService(
      IngestionPipelineRepository repository, IngestionPipeline pipeline) {
    if (pipeline.getService() == null) {
      pipeline.setService(repository.getContainer(pipeline.getId()));
    }
  }

  // A soft-deleted workflow's own secrets were deleted with it.
  private static SecretHolder workflows(SecretsManager manager, Jdbi jdbi) {
    WorkflowRepository repository =
        (WorkflowRepository) Entity.getEntityRepository(Entity.WORKFLOW);
    Storage<Workflow> storage =
        new Storage<>(
            (workflow, namespace) ->
                Boolean.TRUE.equals(workflow.getDeleted())
                    ? Optional.empty()
                    : Optional.of(manager.secretInventory(workflow, namespace)),
            workflow -> {},
            workflow -> repository.storeEntity(workflow, true),
            ownershipLock(manager, repository));
    return new RepositorySecretHolder<>(repository, jdbi, storage);
  }

  // Bot credentials keep fixed ids and no ownership ledger, so a bot write takes no ledger lock.
  private static SecretHolder bots(SecretsManager manager, Jdbi jdbi) {
    UserRepository repository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    Storage<User> storage =
        new Storage<>(
            (user, namespace) -> botInventory(manager, user, namespace),
            user -> {},
            user -> repository.storeEntity(user, true),
            () -> {});
    return new RepositorySecretHolder<>(repository, jdbi, storage);
  }

  private static Optional<SecretInventory> botInventory(
      SecretsManager manager, User user, SecretNamespace namespace) {
    return Boolean.TRUE.equals(user.getIsBot()) && user.getAuthenticationMechanism() != null
        ? Optional.of(
            manager.secretInventory(user.getName(), user.getAuthenticationMechanism(), namespace))
        : Optional.empty();
  }

  private static Runnable ownershipLock(SecretsManager manager, EntityRepository<?> repository) {
    return () ->
        new SecretMapOwnership(repository.getDaoCollection().entityExtensionDAO(), manager).lock();
  }
}
