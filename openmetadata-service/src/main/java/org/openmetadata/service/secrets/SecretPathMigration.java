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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.ServiceLoader;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

/**
 * The {@code migrate-secret-paths} operation. After the secrets manager prefix or the cluster name
 * changes, it re-saves every credential this deployment wrote under the old ones through the
 * entity's own storage path, so each lands at the id the current settings build, and re-points the
 * references other configurations hold to it. Old copies stay until {@code --delete-old}. Without
 * {@link Mode#APPLY} it only reads. ADR:2026-12-16-secrets-move-to-a-new-namespace-by-re-saving
 */
public final class SecretPathMigration {

  public enum Mode {
    REPORT,
    APPLY
  }

  /**
   * @param confirmed asked once, before anything is read, when the mode is {@link Mode#APPLY}
   */
  public record Options(
      SecretNamespace from, Mode mode, boolean deleteOld, BooleanSupplier confirmed) {}

  /** Thrown before anything is read or written; the message says what to change. */
  public static final class Refused extends RuntimeException {
    Refused(String message) {
      super(message);
    }
  }

  /** What the operation reads and writes besides the secrets manager. */
  record Deployment(
      SecretsManager manager,
      List<SecretHolder> holders,
      MovedSecrets movedSecrets,
      Supplier<EntityCacheEviction> cache,
      Supplier<List<SecretsManagerUpdateExtension>> extensions,
      Supplier<OpenMetadataConnection> serverConnection) {}

  private final Deployment deployment;

  SecretPathMigration(Deployment deployment) {
    this.deployment = deployment;
  }

  /** The operation over this deployment's database, cache and secrets manager. */
  public static SecretPathMigration forDeployment(OpenMetadataApplicationConfig config) {
    SecretsManager manager = SecretsManagerFactory.getSecretsManager();
    return new SecretPathMigration(
        new Deployment(
            manager,
            SecretHolders.forDeployment(manager, Entity.getJdbi()),
            new MovedSecrets(() -> Entity.getCollectionDAO().entityExtensionDAO(), manager),
            () -> EntityCacheEviction.open(config.getCacheConfig()),
            SecretPathMigration::installedExtensions,
            () -> new OpenMetadataConnectionBuilder(config).build()));
  }

  /**
   * @throws Refused when the run cannot proceed; nothing was read or written
   */
  public SecretPathMigrationReport run(Options options) {
    requireMovable(options);
    try (EntityCacheEviction cache = openCache(options)) {
      requireConfirmed(options);
      return new SecretPathMigrationRun(deployment, options, cache).execute();
    }
  }

  private void requireMovable(Options options) {
    if (!(deployment.manager() instanceof ExternalSecretsManager)) {
      throw new Refused(
          "The configured secrets manager keeps secrets in the database, so no path can move.");
    }
    if (isBlank(options.from().clusterName())) {
      throw new Refused("Give the cluster name the secrets were written under (--from-cluster).");
    }
    if (isCurrentNamespace(options.from())) {
      throw new Refused(
          "The old prefix and cluster name build the same secret ids as the current ones.");
    }
    if (options.deleteOld() && options.mode() != Mode.APPLY) {
      throw new Refused("--delete-old deletes secrets, so it needs --apply.");
    }
  }

  private boolean isCurrentNamespace(SecretNamespace from) {
    SecretsManager manager = deployment.manager();
    return manager.referencePrefix(from).equals(manager.referencePrefix(manager.namespace()));
  }

  private EntityCacheEviction openCache(Options options) {
    return options.mode() == Mode.APPLY ? deployment.cache().get() : EntityCacheEviction.none();
  }

  private static void requireConfirmed(Options options) {
    if (options.mode() == Mode.APPLY && !options.confirmed().getAsBoolean()) {
      throw new Refused("The move was not confirmed.");
    }
  }

  private static boolean isBlank(String value) {
    return nullOrEmpty(value) || value.isBlank();
  }

  private static List<SecretsManagerUpdateExtension> installedExtensions() {
    return ServiceLoader.load(SecretsManagerUpdateExtension.class).stream()
        .map(ServiceLoader.Provider::get)
        .toList();
  }
}
