/*
 *  Copyright 2021 Collate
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
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceConnectionEntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.SecretsManagerUpdateException;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.ServiceEntityRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.WorkflowRepository;
import org.openmetadata.service.secrets.converter.UnmatchedOptions;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Update service using the configured secret manager.
 *
 * <p>- It will update all the services entities with connection parameters
 *
 * <p>- It will update all the user bots with authentication mechanism
 *
 * <p>- It will update all the ingestion pipelines of type metadata with DBT config
 */
@Slf4j
public class SecretsManagerUpdateService {
  /** After this many unreadable registrations, discovery stops rather than looping on them. */
  static final int MAX_EXTENSION_LOAD_ERRORS = 10;

  private static final String UNLOADABLE_EXTENSION = "an extension that could not be loaded";
  private final SecretsManager secretManager;
  private final SecretsManager oldSecretManager;
  private final UserRepository userRepository;
  private final IngestionPipelineRepository ingestionPipelineRepository;
  private final WorkflowRepository workflowRepository;
  private int repairedEntities;
  private int failedEntities;

  private final Map<
          Class<? extends ServiceConnectionEntityInterface>, ServiceEntityRepository<?, ?>>
      connectionTypeRepositoriesMap;

  public SecretsManagerUpdateService(SecretsManager secretsManager, String clusterName) {
    this.secretManager = secretsManager;
    this.connectionTypeRepositoriesMap = retrieveConnectionTypeRepositoriesMap();
    this.userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    this.ingestionPipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    this.workflowRepository = (WorkflowRepository) Entity.getEntityRepository(Entity.WORKFLOW);
    // by default, it is going to be non-managed secrets manager since decrypt is the same for all
    // of them
    this.oldSecretManager = SecretsManagerFactory.createSecretsManager(null, clusterName);
  }

  /**
   * The summary is logged only once every part has run; an update that stops on an error ends with
   * that error instead, which the caller logs.
   */
  public void updateEntities() {
    updateServices();
    updateBotUsers();
    updateIngestionPipelines();
    updateWorkflows();
    runExtensions(ServiceLoader.load(SecretsManagerUpdateExtension.class).iterator());
    logSummary();
  }

  /**
   * Runs every extension, even after one fails or cannot be loaded, and then fails the update if
   * any did, so the command reports the failure instead of finishing as if every credential was
   * updated. ADR:2026-10-30-distributions-update-their-own-credentials-through-an-extension
   */
  static void runExtensions(Iterator<SecretsManagerUpdateExtension> extensions) {
    List<String> failed = new ArrayList<>();
    int loadErrors = 0;
    boolean exhausted = false;
    while (!exhausted && loadErrors < MAX_EXTENSION_LOAD_ERRORS) {
      try {
        exhausted = !extensions.hasNext();
        if (!exhausted) {
          runExtension(extensions.next(), failed);
        }
      } catch (ServiceConfigurationError e) {
        loadErrors++;
        LOG.error("Skipping a secrets update extension that could not be loaded", e);
        failed.add(UNLOADABLE_EXTENSION);
      }
    }
    requireNoFailures(failed);
  }

  private static void runExtension(SecretsManagerUpdateExtension extension, List<String> failed) {
    try {
      LOG.info("Updating the secrets of extension [{}]", extension.name());
      extension.updateSecrets();
    } catch (RuntimeException e) {
      LOG.error("Failed to update the secrets of extension [{}]", extension.name(), e);
      failed.add(extension.name());
    }
  }

  private static void requireNoFailures(List<String> failed) {
    if (!failed.isEmpty()) {
      throw new SecretsManagerUpdateException(
          String.format("Failed to update the secrets of extensions %s", failed));
    }
  }

  private void updateServices() {
    LOG.info(
        "Updating services in case of an update on the JSON schema: [{}]",
        secretManager.getSecretsManagerProvider().value());
    retrieveServices()
        .forEach(
            service -> {
              try {
                updateService(service);
              } catch (Exception e) {
                failedEntities++;
                LOG.error(
                    "Failed to update service [{}] with id [{}]: {}",
                    service.getName(),
                    service.getId(),
                    e.getMessage());
                // Continue processing other services instead of failing the entire migration
              }
            });
  }

  private void updateBotUsers() {
    LOG.info(
        "Updating bot users in case of an update on the JSON schema: [{}]",
        secretManager.getSecretsManagerProvider().value());
    retrieveBotUsers()
        .forEach(
            botUser -> {
              try {
                updateBotUser(botUser);
              } catch (Exception e) {
                failedEntities++;
                LOG.error(
                    "Failed to update bot user [{}] with id [{}]: {}",
                    botUser.getName(),
                    botUser.getId(),
                    e.getMessage());
                // Continue processing other bot users instead of failing the entire migration
              }
            });
  }

  private void updateIngestionPipelines() {
    LOG.info(
        "Updating ingestion pipelines in case of an update on the JSON schema: [{}]",
        secretManager.getSecretsManagerProvider().value());
    retrieveIngestionPipelines()
        .forEach(
            ingestionPipeline -> {
              try {
                updateIngestionPipeline(ingestionPipeline);
              } catch (Exception e) {
                failedEntities++;
                LOG.error(
                    "Failed to update ingestion pipeline [{}] with id [{}]: {}",
                    ingestionPipeline.getName(),
                    ingestionPipeline.getId(),
                    e.getMessage());
                // Continue processing other pipelines instead of failing the entire migration
              }
            });
  }

  /**
   * Workflows (e.g. Test Connection requests) hold a service connection too, so a converter fix
   * must reach the ones already stored, like it reaches services.
   */
  private void updateWorkflows() {
    LOG.info(
        "Updating workflows in case of an update on the JSON schema: [{}]",
        secretManager.getSecretsManagerProvider().value());
    retrieveWorkflows()
        .forEach(
            workflow -> {
              try {
                updateWorkflow(workflow);
              } catch (Exception e) {
                failedEntities++;
                LOG.error(
                    "Failed to update workflow [{}] with id [{}]: {}",
                    workflow.getName(),
                    workflow.getId(),
                    e.getMessage());
                // Continue processing other workflows instead of failing the entire migration
              }
            });
  }

  private void updateService(ServiceEntityInterface serviceEntityInterface) {
    ServiceEntityRepository<?, ?> repository =
        connectionTypeRepositoriesMap.get(serviceEntityInterface.getConnection().getClass());
    Set<UnmatchedOptions.Repair> repairs = new LinkedHashSet<>();
    try {
      ServiceEntityInterface service =
          repository.getDao().findEntityById(serviceEntityInterface.getId(), Include.ALL);
      // we have to decrypt using the old secrets manager and encrypt again with the new one
      service
          .getConnection()
          .setConfig(
              oldSecretManager.decryptServiceConnectionConfig(
                  service.getConnection().getConfig(),
                  service.getServiceType().value(),
                  repository.getServiceType()));
      service
          .getConnection()
          .setConfig(
              secretManager.encryptServiceConnectionConfig(
                  service.getConnection().getConfig(),
                  service.getServiceType().value(),
                  service.getName(),
                  repository.getServiceType(),
                  UnmatchedOptions.repairOrRefuse(repairs::add)));
      repository.getDao().update(service);
      logRepairs(repository.getEntityType(), service, repairs);
    } catch (EntityNotFoundException e) {
      LOG.warn(
          "Service entity {} not found during secrets migration. Skipping.",
          serviceEntityInterface.getId());
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  private List<ServiceEntityInterface> retrieveServices() {
    return connectionTypeRepositoriesMap.values().stream()
        .map(this::retrieveServices)
        .flatMap(List<ServiceEntityInterface>::stream)
        .collect(Collectors.toList());
  }

  private List<ServiceEntityInterface> retrieveServices(
      ServiceEntityRepository<?, ?> serviceEntityRepository) {
    try {
      return serviceEntityRepository
          .listAfter(
              null,
              EntityUtil.Fields.EMPTY_FIELDS,
              new ListFilter(Include.ALL),
              serviceEntityRepository.getDao().listCount(new ListFilter(Include.ALL)),
              null)
          .getData()
          .stream()
          .map(ServiceEntityInterface.class::cast)
          .filter(
              service ->
                  !Objects.isNull(service.getConnection())
                      && !Objects.isNull(service.getConnection().getConfig()))
          .collect(Collectors.toList());
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  private Map<Class<? extends ServiceConnectionEntityInterface>, ServiceEntityRepository<?, ?>>
      retrieveConnectionTypeRepositoriesMap() {
    Map<Class<? extends ServiceConnectionEntityInterface>, ServiceEntityRepository<?, ?>>
        connTypeRepositoriesMap =
            Entity.getEntityList().stream()
                .map(this::retrieveServiceRepository)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .collect(
                    Collectors.toMap(
                        ServiceEntityRepository::getServiceConnectionClass, Function.identity()));

    if (connTypeRepositoriesMap.isEmpty()) {
      throw new SecretsManagerUpdateException("Unexpected error: ServiceRepository not found.");
    }
    return connTypeRepositoriesMap;
  }

  private Optional<ServiceEntityRepository<?, ?>> retrieveServiceRepository(String entityType) {
    try {
      EntityRepository<? extends EntityInterface<?>> repository =
          Entity.getEntityRepository(entityType);
      if (ServiceEntityRepository.class.isAssignableFrom(repository.getClass())) {
        return Optional.of(((ServiceEntityRepository<?, ?>) repository));
      }
      return Optional.empty();
    } catch (EntityNotFoundException e) {
      return Optional.empty();
    }
  }

  private List<User> retrieveBotUsers() {
    try {
      return userRepository
          .listAfter(
              null,
              new Fields(Set.of("authenticationMechanism")),
              new ListFilter(),
              userRepository.getDao().listCount(new ListFilter()),
              null)
          .getData()
          .stream()
          .filter(user -> Boolean.TRUE.equals(user.getIsBot()))
          .collect(Collectors.toList());
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  private void updateBotUser(User botUser) {
    try {
      User user = userRepository.getDao().findEntityById(botUser.getId());
      oldSecretManager.decryptAuthenticationMechanism(
          botUser.getName(), user.getAuthenticationMechanism());
      secretManager.encryptAuthenticationMechanism(
          botUser.getName(), user.getAuthenticationMechanism());
      userRepository.getDao().update(user);
    } catch (EntityNotFoundException e) {
      LOG.warn("Bot user {} not found during secrets migration. Skipping.", botUser.getId());
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  private List<IngestionPipeline> retrieveIngestionPipelines() {
    try {
      Fields fields = new Fields(Set.of("service"));
      List<IngestionPipeline> pipelines =
          ingestionPipelineRepository
              .listAfter(
                  null,
                  fields,
                  new ListFilter(),
                  ingestionPipelineRepository.getDao().listCount(new ListFilter()),
                  null)
              .getData();

      LOG.info(
          "Successfully retrieved {} ingestion pipelines for secrets migration", pipelines.size());
      return pipelines;
    } catch (UnhandledServerException e) {
      if (e.getMessage().contains("does not have expected relationship contains")) {
        LOG.warn("Found orphaned pipelines, filtering them out: {}", e.getMessage());
        return retrievePipelinesIndividually();
      }
      // Re-throw if it's a different UnhandledServerException
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    } catch (Exception e) {
      LOG.error("Failed to retrieve ingestion pipelines: {}", e.getMessage());
      return Collections.emptyList();
    }
  }

  private List<IngestionPipeline> retrievePipelinesIndividually() {
    List<IngestionPipeline> validPipelines = new ArrayList<>();
    try {
      int totalCount = ingestionPipelineRepository.getDao().listCount(new ListFilter());
      List<String> pipelineJsons =
          ingestionPipelineRepository.getDao().listAfter(new ListFilter(), totalCount, 0);

      LOG.info("Processing {} pipelines individually to filter out orphaned ones", totalCount);

      int skippedCount = 0;
      for (String pipelineJson : pipelineJsons) {
        try {
          IngestionPipeline pipeline = JsonUtils.readValue(pipelineJson, IngestionPipeline.class);
          IngestionPipeline fullPipeline =
              ingestionPipelineRepository.get(
                  null, pipeline.getId(), ingestionPipelineRepository.getFields("service"));

          if (fullPipeline != null && fullPipeline.getService() != null) {
            validPipelines.add(fullPipeline);
          }
        } catch (UnhandledServerException e) {
          if (e.getMessage().contains("does not have expected relationship contains")) {
            try {
              IngestionPipeline basicInfo =
                  JsonUtils.readValue(pipelineJson, IngestionPipeline.class);
              LOG.warn(
                  "Skipping orphaned ingestion pipeline {} (id: {}) - no service relationship",
                  basicInfo.getName(),
                  basicInfo.getId());
              skippedCount++;
            } catch (Exception parseEx) {
              LOG.warn("Skipping orphaned ingestion pipeline - unable to parse details");
              skippedCount++;
            }
          } else {
            throw new SecretsManagerUpdateException(
                String.format("Failed to load ingestion pipeline: %s", e.getMessage()), e);
          }
        } catch (Exception e) {
          throw new SecretsManagerUpdateException(
              String.format("Unexpected error loading ingestion pipeline: %s", e.getMessage()), e);
        }
      }

      LOG.info(
          "Successfully filtered pipelines: {} valid, {} skipped out of {} total",
          validPipelines.size(),
          skippedCount,
          totalCount);

      return validPipelines;
    } catch (Exception e) {
      LOG.error("Failed to retrieve pipelines individually: {}", e.getMessage());
      return Collections.emptyList();
    }
  }

  private List<Workflow> retrieveWorkflows() {
    try {
      return workflowRepository
          .listAfter(
              null,
              EntityUtil.Fields.EMPTY_FIELDS,
              new ListFilter(Include.ALL),
              workflowRepository.getDao().listCount(new ListFilter(Include.ALL)),
              null)
          .getData();
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  private void updateIngestionPipeline(IngestionPipeline ingestionPipeline) {
    Set<UnmatchedOptions.Repair> repairs = new LinkedHashSet<>();
    try {
      IngestionPipeline ingestion =
          ingestionPipelineRepository.getDao().findEntityById(ingestionPipeline.getId());
      // we have to decrypt using the old secrets manager and encrypt again with the new one
      oldSecretManager.decryptIngestionPipeline(ingestion);
      secretManager.encryptIngestionPipeline(
          ingestion, UnmatchedOptions.repairOrRefuse(repairs::add));
      ingestionPipelineRepository.getDao().update(ingestion);
      logRepairs(Entity.INGESTION_PIPELINE, ingestion, repairs);
    } catch (EntityNotFoundException e) {
      LOG.warn(
          "Ingestion pipeline {} not found during secrets migration. Skipping.",
          ingestionPipeline.getId());
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  private void updateWorkflow(Workflow workflow) {
    Set<UnmatchedOptions.Repair> repairs = new LinkedHashSet<>();
    try {
      Workflow workflowObject =
          workflowRepository.getDao().findEntityById(workflow.getId(), Include.ALL);
      // we have to decrypt using the old secrets manager and encrypt again with the new one
      workflowObject = oldSecretManager.decryptWorkflow(workflowObject);
      workflowObject =
          secretManager.encryptWorkflow(
              workflowObject, UnmatchedOptions.repairOrRefuse(repairs::add));
      workflowRepository.getDao().update(workflowObject);
      logRepairs(Entity.WORKFLOW, workflowObject, repairs);
    } catch (EntityNotFoundException e) {
      LOG.warn("Workflow {} not found during secrets migration. Skipping.", workflow.getId());
    } catch (Exception e) {
      throw new SecretsManagerUpdateException(e.getMessage(), e.getCause());
    }
  }

  /**
   * A value stored before a secret-bearing {@code oneOf} had to match one option is repaired when
   * {@code migrate} stores it again, the way editing and saving the connection repairs it: the keys
   * no option declares are removed. Nothing is removed silently, so each repair is logged with the
   * names of the keys, never a value. A value that cannot be repaired fails its row, which stays as
   * it is and is logged by the caller.
   * ADR:2026-11-19-a-secret-bearing-oneof-value-must-match-one-option
   */
  private void logRepairs(
      String entityType, EntityInterface<?> entity, Set<UnmatchedOptions.Repair> repairs) {
    String name = entity.getName() == null ? entity.getId().toString() : entity.getName();
    repairs.forEach(repair -> LOG.warn(removalLine(entityType, name, repair)));
    repairedEntities += repairs.isEmpty() ? 0 : 1;
  }

  static String removalLine(String entityType, String entityName, UnmatchedOptions.Repair repair) {
    return String.format(
        "Upgrade removed keys %s that no option of %s declares from %s [%s]",
        repair.removedKeys(), repair.subject(), entityType, entityName);
  }

  /** One line after the update, so an admin learns from the end of the log what to look for. */
  private void logSummary() {
    String summary = summaryLine(repairedEntities, failedEntities);
    if (repairedEntities + failedEntities > 0) {
      LOG.warn(summary);
    } else {
      LOG.info(summary);
    }
  }

  static String summaryLine(int repaired, int failed) {
    return String.format(
        "Secrets update finished: %d repaired (each logged as \"Upgrade removed keys\"), %d could"
            + " not be updated and keep their stored values (each logged as \"Failed to update\").",
        repaired, failed);
  }
}
