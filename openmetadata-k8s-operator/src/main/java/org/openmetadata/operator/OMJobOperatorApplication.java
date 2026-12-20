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

package org.openmetadata.operator;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.Operator;
import io.javaoperatorsdk.operator.api.config.ConfigurationService;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.Configuration;
import io.kubernetes.client.openapi.apis.VersionApi;
import io.kubernetes.client.util.Config;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.operator.config.OperatorConfig;
import org.openmetadata.operator.controller.CronOMJobReconciler;
import org.openmetadata.operator.controller.OMJobReconciler;
import org.openmetadata.operator.service.HealthCheckService;
import org.openmetadata.operator.service.HealthCheckService.HealthStatus;
import org.openmetadata.operator.service.ReconcileProgressCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main application class for the OMJob Kubernetes operator.
 *
 * This operator watches OMJob custom resources and orchestrates a two-stage
 * execution pattern:
 * 1. Creates and monitors main ingestion pod
 * 2. After main pod completion (ANY reason), creates exit handler pod
 *
 * This guarantees exit handler execution for all termination scenarios,
 * addressing limitations of Kubernetes preStop lifecycle hooks.
 */
public class OMJobOperatorApplication {

  private static final Logger LOG = LoggerFactory.getLogger(OMJobOperatorApplication.class);
  private static final String ALL_NAMESPACES = "ALL";

  /**
   * Check K8s API connectivity by fetching the server version.
   * This is a lightweight call that verifies the API server is reachable.
   */
  private static HealthStatus checkK8sApi(VersionApi versionApi) {
    try {
      versionApi.getCode();
      return new HealthStatus(true, true, "OK");
    } catch (Exception e) {
      LOG.warn("K8s API health check failed: {}", e.getMessage());
      LOG.debug("K8s API health check exception details", e);
      return new HealthStatus(false, false, "K8s API unreachable: " + e.getMessage());
    }
  }

  /**
   * Parses {@code WATCH_NAMESPACES}: a comma-separated list of namespaces, or {@code ALL}. Returns
   * an empty set when every namespace should be watched (unset, blank, or {@code ALL}).
   *
   * <p>{@code ALL} is case-sensitive because the Helm chart's RBAC template compares it the same
   * way: for {@code all} the chart grants access only in a namespace named {@code all}, so
   * watching every namespace would leave the operator without permission to start.
   */
  static Set<String> parseWatchNamespaces(final String raw) {
    final Set<String> namespaces = new LinkedHashSet<>();
    if (raw != null && !ALL_NAMESPACES.equals(raw.trim())) {
      for (final String namespace : raw.split(",")) {
        if (!namespace.isBlank()) {
          namespaces.add(namespace.trim());
        }
      }
    }
    return Collections.unmodifiableSet(namespaces);
  }

  @SafeVarargs
  static void registerReconcilers(
      final Operator operator,
      final Set<String> namespaces,
      final Reconciler<? extends HasMetadata>... reconcilers) {
    for (final Reconciler<? extends HasMetadata> reconciler : reconcilers) {
      if (namespaces.isEmpty()) {
        operator.register(reconciler);
      } else {
        operator.register(reconciler, config -> config.settingNamespaces(namespaces));
      }
    }
  }

  /**
   * Starts the check behind /health. Call it once the operator has started, so resources that
   * already exist get their whole grace period. Returns empty, and leaves /health as it was, when
   * the grace is zero.
   */
  static Optional<ReconcileProgressCheck> startProgressCheck(
      final KubernetesClient client,
      final Set<String> watchNamespaces,
      final Duration grace,
      final Duration interval,
      final HealthCheckService healthService) {
    Optional<ReconcileProgressCheck> started = Optional.empty();
    if (!grace.isZero()) {
      final ReconcileProgressCheck progressCheck =
          new ReconcileProgressCheck(
              client, watchNamespaces, grace, Clock.systemUTC(), healthService.getMeterRegistry());
      progressCheck.start(interval);
      healthService.setLivenessCheck(progressCheck::liveness);
      LOG.info(
          "/health fails when an OMJob or CronOMJob has no status after {}s (checked every {}s)",
          grace.toSeconds(),
          interval.toSeconds());
      started = Optional.of(progressCheck);
    } else {
      LOG.info("Reconcile progress check disabled; /health reports only that the process is up");
    }
    return started;
  }

  public static void main(String[] args) {
    HealthCheckService healthService = null;

    try {
      LOG.info("Starting OMJob Operator...");

      // Load operator configuration
      OperatorConfig operatorConfig = new OperatorConfig();
      LOG.info("Operator configuration: {}", operatorConfig);

      // Start health check service
      healthService = new HealthCheckService(operatorConfig.getHealthCheckPort());
      healthService.start();

      // Initialize Kubernetes client
      ApiClient client = Config.defaultClient();
      Configuration.setDefaultApiClient(client);

      final String watchNamespacesEnv = System.getenv("WATCH_NAMESPACES");
      LOG.info("WATCH_NAMESPACES environment variable: {}", watchNamespacesEnv);
      final Set<String> watchNamespaces = parseWatchNamespaces(watchNamespacesEnv);

      ConfigurationService configuration =
          ConfigurationService.newOverriddenConfigurationService(
              overrider ->
                  overrider
                      .checkingCRDAndValidateLocalModel(false) // CRD is installed via Helm
                      .withConcurrentReconciliationThreads(
                          5) // Allow multiple concurrent reconciliations
              );

      // Create and configure operator
      Operator operator = new Operator(configuration);

      registerReconcilers(
          operator,
          watchNamespaces,
          new OMJobReconciler(operatorConfig),
          new CronOMJobReconciler(operatorConfig));

      // Start operator
      operator.start();
      final Optional<ReconcileProgressCheck> progressCheck =
          startProgressCheck(
              operator.getKubernetesClient(),
              watchNamespaces,
              Duration.ofSeconds(operatorConfig.getProgressGraceSeconds()),
              Duration.ofSeconds(operatorConfig.getProgressCheckIntervalSeconds()),
              healthService);

      // Configure K8s API health check
      VersionApi versionApi = new VersionApi(client);
      healthService.setK8sHealthCheck(() -> checkK8sApi(versionApi));

      // Mark as ready after successful startup
      healthService.setReady(true);

      LOG.info("OMJob Operator started successfully");

      LOG.info(
          "Watching for OMJob resources in {}",
          watchNamespaces.isEmpty() ? "all namespaces" : "namespaces " + watchNamespaces);

      // Keep reference to health service for shutdown
      final HealthCheckService finalHealthService = healthService;

      // Keep operator running
      Runtime.getRuntime()
          .addShutdownHook(
              new Thread(
                  () -> {
                    LOG.info("Shutting down OMJob Operator...");
                    finalHealthService.setReady(false);
                    progressCheck.ifPresent(ReconcileProgressCheck::stop);
                    operator.stop();
                    finalHealthService.stop();
                    LOG.info("OMJob Operator stopped");
                  }));

      // Block main thread to keep operator alive
      Thread.currentThread().join();

    } catch (Exception e) {
      LOG.error("Failed to start OMJob Operator", e);
      if (healthService != null) {
        healthService.stop();
      }
      System.exit(1);
    }
  }
}
