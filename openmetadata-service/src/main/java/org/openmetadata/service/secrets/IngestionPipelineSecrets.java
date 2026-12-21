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

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.secrets.masker.ConnectionSecretsGuard;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

/**
 * What each caller is shown of an ingestion pipeline and what a write keeps, in one place: every
 * response that carries a pipeline goes through {@link #view}, a PUT through {@link #restore}, and
 * change events and MCP through {@link #asPerson}. Every path that hands a pipeline to the pipeline
 * service client prepares it here too, so the two cannot drift.
 */
public final class IngestionPipelineSecrets {

  private static final List<String> APPLICATION_CONFIG_FIELDS =
      List.of("appConfig", "appPrivateConfig");
  static final String APPLICATION_CONFIG_WRITE_REFUSED =
      "Only a bot can set the appConfig or appPrivateConfig of an application pipeline. Leave both"
          + " out of the pipeline and edit the app's configuration on the App instead.";

  private IngestionPipelineSecrets() {}

  /**
   * {@code ingestionPipeline}, changed in place, as the caller of {@code securityContext} is shown
   * it: without its source config unless the caller may view all of it, decrypted for a bot, and
   * with its secrets masked and its application configuration left out for anyone else. Never with
   * the bot connection a run signs in with.
   */
  public static IngestionPipeline view(
      Authorizer authorizer, SecurityContext securityContext, IngestionPipeline ingestionPipeline) {
    boolean bot = isBot(authorizer, securityContext);
    if (!viewsAll(authorizer, securityContext, ingestionPipeline)) {
      ingestionPipeline.getSourceConfig().setConfig(null);
    }
    if (!bot) {
      removeApplicationConfig(ingestionPipeline);
    }
    SecretsManagerFactory.getSecretsManager().decryptIngestionPipeline(ingestionPipeline);
    ingestionPipeline.setOpenMetadataServerConnection(null);
    if (!bot) {
      EntityMaskerFactory.getEntityMasker().maskIngestionPipeline(ingestionPipeline);
    }
    return ingestionPipeline;
  }

  /**
   * {@code ingestionPipeline} as a change event or an MCP response records it, whoever made the
   * change: an application pipeline is copied without its application configuration, since admins
   * and alert destinations read change events. Any other pipeline is returned as it is.
   */
  public static IngestionPipeline asPerson(IngestionPipeline ingestionPipeline) {
    return isApplicationPipeline(ingestionPipeline)
        ? copyWithoutApplicationConfig(ingestionPipeline)
        : ingestionPipeline;
  }

  /**
   * Whether {@code patch} reads a value of {@code stored} that a person is not shown. Applied to the
   * stored pipeline and to a copy with each such value masked in place, the patch must succeed or
   * fail on both, and give two results a person is shown the same way. A copy, move or test of a
   * secret or of the application configuration does not; an edit of anything else, or of a hidden
   * value at its own path, does. The rule holds for every caller, bots included.
   */
  public static boolean readsSecret(IngestionPipeline stored, JsonPatch patch) {
    IngestionPipeline storedCopy = JsonUtils.deepCopy(stored, IngestionPipeline.class);
    return !shownAfter(storedCopy, patch).equals(shownAfter(withHiddenValuesMasked(stored), patch));
  }

  /**
   * Puts back into a PUT of {@code ingestionPipeline} what its caller was not shown of {@code
   * stored}, which is null for a create: each secret sent back masked, and the application
   * configuration left out. A caller who cannot read stored secrets keeps a masked one only while
   * the source it belongs to points where it did; see {@link ConnectionSecretsGuard}.
   */
  public static void restore(
      SecurityContext securityContext,
      IngestionPipeline ingestionPipeline,
      IngestionPipeline stored) {
    if (stored != null && !ConnectionSecretsGuard.readsStoredSecrets(securityContext)) {
      ConnectionSecretsGuard.requireSecretsReenteredOnRetarget(ingestionPipeline, stored);
    }
    keepStoredApplicationConfig(ingestionPipeline, stored);
    EntityMaskerFactory.getEntityMasker().unmaskIngestionPipeline(ingestionPipeline, stored);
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
    if (!isBot(authorizer, securityContext)
        && !applicationConfigOf(ingestionPipeline)
            .equals(applicationConfigOf(storedIngestionPipeline))) {
      throw new BadRequestException(APPLICATION_CONFIG_WRITE_REFUSED);
    }
  }

  /**
   * Prepares {@code ingestionPipeline} for the deploy, run or kill its caller asked for: decrypted
   * and carrying the bot connection the run signs in with, and without its source config unless the
   * caller may view all of it.
   */
  public static void decryptOrNullify(
      Authorizer authorizer,
      SecurityContext securityContext,
      OpenMetadataApplicationConfig config,
      IngestionPipeline ingestionPipeline) {
    if (!viewsAll(authorizer, securityContext, ingestionPipeline)) {
      ingestionPipeline.getSourceConfig().setConfig(null);
    }
    prepareForPipelineService(config, ingestionPipeline);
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
    OpenMetadataConnection openMetadataServerConnection =
        new OpenMetadataConnectionBuilder(config, ingestionPipeline).build();
    ingestionPipeline.setOpenMetadataServerConnection(
        secretsManager.encryptOpenMetadataConnection(openMetadataServerConnection, false));
  }

  /** The one place that decides whether a caller reads stored values: only a bot does. */
  private static boolean isBot(Authorizer authorizer, SecurityContext securityContext) {
    return !authorizer.shouldMaskPasswords(securityContext);
  }

  /**
   * Whether the caller may view all of {@code ingestionPipeline}. A pipeline a hard delete has just
   * removed can no longer be checked, so it counts as not viewable.
   */
  private static boolean viewsAll(
      Authorizer authorizer, SecurityContext securityContext, IngestionPipeline ingestionPipeline) {
    boolean viewsAll = true;
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.INGESTION_PIPELINE, MetadataOperation.VIEW_ALL),
          new ResourceContext<>(
              Entity.INGESTION_PIPELINE, ingestionPipeline.getId(), null, Include.ALL));
    } catch (AuthorizationException | EntityNotFoundException e) {
      viewsAll = false;
    }
    return viewsAll;
  }

  /** What {@code patch} makes of {@code ingestionPipeline}, as a person is shown it. */
  private static Optional<JsonNode> shownAfter(
      IngestionPipeline ingestionPipeline, JsonPatch patch) {
    Optional<JsonNode> shown;
    try {
      IngestionPipeline patched =
          JsonUtils.applyPatch(ingestionPipeline, patch, IngestionPipeline.class);
      shown = Optional.of(JsonUtils.valueToTree(shownToAPerson(patched)));
    } catch (RuntimeException e) {
      // applyPatch reports a patch that does not apply as JsonException, IllegalArgumentException
      // or a plain RuntimeException; only whether it applied matters here.
      shown = Optional.empty();
    }
    return shown;
  }

  /**
   * A copy of {@code ingestionPipeline} with every value a person is not shown masked in place,
   * the application configuration's included, so a patch at a hidden value's own path applies to
   * it as it does to the stored pipeline.
   */
  private static IngestionPipeline withHiddenValuesMasked(IngestionPipeline ingestionPipeline) {
    IngestionPipeline masked = JsonUtils.deepCopy(ingestionPipeline, IngestionPipeline.class);
    if (isApplicationPipeline(masked)) {
      Map<String, Object> config = configOf(masked);
      APPLICATION_CONFIG_FIELDS.stream()
          .filter(config::containsKey)
          .forEach(field -> config.put(field, maskedLeaves(config.get(field))));
      masked.getSourceConfig().setConfig(config);
    }
    masked.setOpenMetadataServerConnection(null);
    EntityMaskerFactory.getEntityMasker().maskIngestionPipeline(masked);
    return masked;
  }

  private static Object maskedLeaves(Object value) {
    return switch (value) {
      case Map<?, ?> map -> {
        Map<Object, Object> masked = new LinkedHashMap<>();
        map.forEach((key, child) -> masked.put(key, maskedLeaves(child)));
        yield masked;
      }
      case List<?> list -> list.stream().map(IngestionPipelineSecrets::maskedLeaves).toList();
      case null -> null;
      default -> PasswordEntityMasker.PASSWORD_MASK;
    };
  }

  private static IngestionPipeline shownToAPerson(IngestionPipeline ingestionPipeline) {
    IngestionPipeline shown = copyWithoutApplicationConfig(ingestionPipeline);
    shown.setOpenMetadataServerConnection(null);
    EntityMaskerFactory.getEntityMasker().maskIngestionPipeline(shown);
    return shown;
  }

  /**
   * Leaves out an application pipeline's {@code appConfig} and {@code appPrivateConfig}. The app
   * reads them with its bot, and people read and edit an app's configuration on the App entity.
   * ADR:2026-12-02-application-pipeline-configuration-is-returned-only-to-bots
   */
  static void removeApplicationConfig(IngestionPipeline ingestionPipeline) {
    if (isApplicationPipeline(ingestionPipeline)) {
      Map<String, Object> config = configOf(ingestionPipeline);
      APPLICATION_CONFIG_FIELDS.forEach(config::remove);
      ingestionPipeline.getSourceConfig().setConfig(config);
    }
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
  static void keepStoredApplicationConfig(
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
}
