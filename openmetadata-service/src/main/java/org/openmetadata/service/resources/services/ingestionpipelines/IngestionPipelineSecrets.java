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

package org.openmetadata.service.resources.services.ingestionpipelines;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

/**
 * Prepares an ingestion pipeline's secrets for a caller. Shared so that every code path which hands
 * a pipeline to the pipeline service client resolves secrets identically - a second implementation
 * would be free to drift from this one on the details that matter for security.
 */
public final class IngestionPipelineSecrets {

  private static final List<String> APPLICATION_CONFIG_FIELDS =
      List.of("appConfig", "appPrivateConfig");
  static final String APPLICATION_CONFIG_WRITE_REFUSED =
      "Only a bot can set the appConfig or appPrivateConfig of an application pipeline. Leave both"
          + " out of the pipeline and edit the app's configuration on the App instead.";

  private IngestionPipelineSecrets() {}

  /**
   * @param forceNotMask true for deploy/run operations, which need the bot's OpenMetadata
   *     connection. API responses pass false so the JWT token is never serialized back to a client.
   */
  public static void decryptOrNullify(
      Authorizer authorizer,
      SecurityContext securityContext,
      OpenMetadataApplicationConfig config,
      IngestionPipeline ingestionPipeline,
      boolean forceNotMask) {
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    boolean masked = authorizer.shouldMaskPasswords(securityContext) && !forceNotMask;
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.INGESTION_PIPELINE, MetadataOperation.VIEW_ALL),
          new ResourceContext<>(Entity.INGESTION_PIPELINE, ingestionPipeline.getId(), null));
    } catch (AuthorizationException e) {
      ingestionPipeline.getSourceConfig().setConfig(null);
    }
    if (masked) {
      removeApplicationConfig(ingestionPipeline);
    }
    secretsManager.decryptIngestionPipeline(ingestionPipeline);
    setOpenMetadataServerConnection(config, ingestionPipeline, forceNotMask, secretsManager);

    if (masked) {
      EntityMaskerFactory.getEntityMasker().maskIngestionPipeline(ingestionPipeline);
    }
  }

  /**
   * The application configuration of {@code ingestionPipeline} as a caller of {@code
   * securityContext} reads it: kept for a bot, left out for anyone else. For a response that returns
   * the pipeline as stored, without {@link #decryptOrNullify}.
   */
  public static IngestionPipeline forCaller(
      Authorizer authorizer, SecurityContext securityContext, IngestionPipeline ingestionPipeline) {
    if (authorizer.shouldMaskPasswords(securityContext)) {
      removeApplicationConfig(ingestionPipeline);
    }
    return ingestionPipeline;
  }

  /**
   * Leaves out an application pipeline's {@code appConfig} and {@code appPrivateConfig}. The app
   * reads them with its bot, and people read and edit an app's configuration on the App entity.
   * ADR:2026-12-02-application-pipeline-configuration-is-returned-only-to-bots
   */
  public static void removeApplicationConfig(IngestionPipeline ingestionPipeline) {
    if (isApplicationPipeline(ingestionPipeline)) {
      Map<String, Object> config = configOf(ingestionPipeline);
      APPLICATION_CONFIG_FIELDS.forEach(config::remove);
      ingestionPipeline.getSourceConfig().setConfig(config);
    }
  }

  /**
   * {@code ingestionPipeline} as a change event records it, whoever made the change: an application
   * pipeline is copied without its application configuration, since admins and alert destinations
   * read change events. Any other pipeline is returned as it is.
   */
  public static IngestionPipeline withoutApplicationConfig(IngestionPipeline ingestionPipeline) {
    return isApplicationPipeline(ingestionPipeline)
        ? copyWithoutApplicationConfig(ingestionPipeline)
        : ingestionPipeline;
  }

  private static IngestionPipeline copyWithoutApplicationConfig(
      IngestionPipeline ingestionPipeline) {
    IngestionPipeline copy = JsonUtils.deepCopy(ingestionPipeline, IngestionPipeline.class);
    removeApplicationConfig(copy);
    return copy;
  }

  /**
   * A write that leaves out an application pipeline's {@code appConfig} or {@code
   * appPrivateConfig} keeps the stored one, so a pipeline read without them and sent back unchanged
   * keeps its app's configuration.
   */
  public static void keepStoredApplicationConfig(
      IngestionPipeline ingestionPipeline, IngestionPipeline storedIngestionPipeline) {
    if (isApplicationPipeline(ingestionPipeline)
        && isApplicationPipeline(storedIngestionPipeline)) {
      Map<String, Object> incoming = configOf(ingestionPipeline);
      Map<String, Object> stored = configOf(storedIngestionPipeline);
      APPLICATION_CONFIG_FIELDS.stream()
          .filter(field -> incoming.get(field) == null && stored.get(field) != null)
          .forEach(field -> incoming.put(field, stored.get(field)));
      ingestionPipeline.getSourceConfig().setConfig(incoming);
    }
  }

  /**
   * Accepts a write that adds, changes or removes an application pipeline's {@code appConfig} or
   * {@code appPrivateConfig} only from a bot. {@code storedIngestionPipeline} is null for a create.
   * Apps update their pipeline through the repository, and people edit an app's configuration on
   * the App entity. ADR:2026-12-02-application-pipeline-configuration-is-returned-only-to-bots
   */
  public static void acceptApplicationConfigOnlyFromBots(
      Authorizer authorizer,
      SecurityContext securityContext,
      IngestionPipeline ingestionPipeline,
      IngestionPipeline storedIngestionPipeline) {
    if (authorizer.shouldMaskPasswords(securityContext)
        && !applicationConfigOf(ingestionPipeline)
            .equals(applicationConfigOf(storedIngestionPipeline))) {
      throw new BadRequestException(APPLICATION_CONFIG_WRITE_REFUSED);
    }
  }

  /**
   * An application pipeline's {@code appConfig} and {@code appPrivateConfig}, as JSON. An empty map
   * counts as left out, since it carries no configuration.
   */
  private static Map<String, JsonNode> applicationConfigOf(IngestionPipeline ingestionPipeline) {
    Map<String, JsonNode> applicationConfig = new LinkedHashMap<>();
    if (isApplicationPipeline(ingestionPipeline)) {
      Map<String, Object> config = configOf(ingestionPipeline);
      APPLICATION_CONFIG_FIELDS.stream()
          .filter(field -> hasContent(config.get(field)))
          .forEach(
              field ->
                  applicationConfig.put(
                      field, JsonUtils.readTree(JsonUtils.pojoToJson(config.get(field)))));
    }
    return applicationConfig;
  }

  private static boolean hasContent(Object value) {
    return value != null && !(value instanceof Map<?, ?> map && map.isEmpty());
  }

  private static boolean isApplicationPipeline(IngestionPipeline ingestionPipeline) {
    return ingestionPipeline != null
        && PipelineType.APPLICATION.equals(ingestionPipeline.getPipelineType())
        && ingestionPipeline.getSourceConfig() != null
        && ingestionPipeline.getSourceConfig().getConfig() != null;
  }

  /** A copy of the source config as a map, whatever keys a stored pipeline carries. */
  private static Map<String, Object> configOf(IngestionPipeline ingestionPipeline) {
    return new LinkedHashMap<>(JsonUtils.getMap(ingestionPipeline.getSourceConfig().getConfig()));
  }

  /**
   * The deploy/run preparation of {@link #decryptOrNullify}, for server-side callers with no request
   * to authorize (e.g. background jobs). Storage never keeps the bot connection, so a pipeline read
   * back from it needs this before it goes to the pipeline service client.
   */
  public static void prepareForPipelineService(
      OpenMetadataApplicationConfig config, IngestionPipeline ingestionPipeline) {
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    secretsManager.decryptIngestionPipeline(ingestionPipeline);
    attachOpenMetadataServerConnection(config, ingestionPipeline, secretsManager);
  }

  private static void setOpenMetadataServerConnection(
      OpenMetadataApplicationConfig config,
      IngestionPipeline ingestionPipeline,
      boolean forceNotMask,
      SecretsManager secretsManager) {
    if (forceNotMask) {
      attachOpenMetadataServerConnection(config, ingestionPipeline, secretsManager);
    } else {
      ingestionPipeline.setOpenMetadataServerConnection(null);
    }
  }

  private static void attachOpenMetadataServerConnection(
      OpenMetadataApplicationConfig config,
      IngestionPipeline ingestionPipeline,
      SecretsManager secretsManager) {
    OpenMetadataConnection openMetadataServerConnection =
        new OpenMetadataConnectionBuilder(config, ingestionPipeline).build();
    ingestionPipeline.setOpenMetadataServerConnection(
        secretsManager.encryptOpenMetadataConnection(openMetadataServerConnection, false));
  }
}
