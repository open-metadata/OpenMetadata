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

package org.openmetadata.operator.controller;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.ErrorStatusUpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import org.openmetadata.operator.config.OperatorConfig;
import org.openmetadata.operator.model.OMJobPhase;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.model.OMJobStatus;
import org.openmetadata.operator.service.EventPublisher;
import org.openmetadata.operator.service.PodManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main reconciler for OMJob custom resources.
 *
 * This implements the two-stage execution pattern:
 * 1. Creates and monitors main ingestion pod
 * 2. After main pod completion, creates exit handler pod
 * 3. Updates OMJob status throughout the lifecycle
 *
 * The reconciler ensures guaranteed exit handler execution for ALL
 * pod termination scenarios.
 *
 * Namespace configuration is controlled by WATCH_NAMESPACES environment variable.
 */
@ControllerConfiguration(name = "omjob-controller")
public class OMJobReconciler implements Reconciler<OMJobResource> {

  private static final Logger LOG = LoggerFactory.getLogger(OMJobReconciler.class);

  static final String REASON_RESOURCES_CLEANED_UP = "ResourcesCleanedUp";
  static final String MESSAGE_RESOURCES_CLEANED_UP = "Deleted %d pods after TTL expiration";
  static final String REASON_MISSED_START_DEADLINE = "MissedStartDeadline";
  static final String MESSAGE_MISSED_START_DEADLINE =
      "Not started within its starting deadline of %d seconds (first handled %d seconds after"
          + " creation)";

  private PodManager podManager;
  private EventPublisher eventPublisher;
  private final OperatorConfig config;

  // Reconciliation intervals
  private final Duration pollingInterval;
  private final Duration requeueDelay;

  public OMJobReconciler() {
    this(new OperatorConfig());
  }

  public OMJobReconciler(OperatorConfig config) {
    this.config = config;
    this.pollingInterval = Duration.ofSeconds(config.getPollingIntervalSeconds());
    this.requeueDelay = Duration.ofSeconds(config.getRequeueDelaySeconds());
    LOG.info(
        "OMJobReconciler configured with polling interval: {} seconds, requeue delay: {} seconds",
        config.getPollingIntervalSeconds(),
        config.getRequeueDelaySeconds());
  }

  @Override
  public UpdateControl<OMJobResource> reconcile(
      OMJobResource omJob, Context<OMJobResource> context) {
    String omJobName = omJob.getMetadata().getName();
    String namespace = omJob.getMetadata().getNamespace();

    // Initialize managers with client from context if not already done
    if (podManager == null) {
      KubernetesClient client = context.getClient();
      this.podManager = new PodManager(client);
      this.eventPublisher = new EventPublisher(client);
    }

    LOG.info("Reconciling OMJob: {} in namespace: {}", omJobName, namespace);

    try {
      // Initialize status if needed
      if (omJob.getStatus() == null) {
        omJob.setStatus(new OMJobStatus());
      }

      OMJobStatus status = omJob.getStatus();
      OMJobPhase currentPhase = status.getPhase();

      LOG.debug("Current phase for OMJob {}: {}", omJobName, currentPhase);

      // State machine for OMJob lifecycle
      switch (currentPhase) {
        case PENDING:
          return handlePendingPhase(omJob);

        case RUNNING:
          return handleRunningPhase(omJob);

        case EXIT_HANDLER_RUNNING:
          return handleExitHandlerRunningPhase(omJob);

        case SUCCEEDED:
        case FAILED:
          return handleTerminalPhase(omJob);

        default:
          LOG.warn("Unknown phase for OMJob {}: {}", omJobName, currentPhase);
          return UpdateControl.<OMJobResource>noUpdate();
      }

    } catch (Exception e) {
      LOG.error("Error reconciling OMJob: {}", omJobName, e);

      // Update status to failed
      omJob.getStatus().transitionTo(OMJobPhase.FAILED, "Reconciliation error: " + e.getMessage());

      eventPublisher.publishWarningEvent(
          omJob, "ReconciliationError", "Failed to reconcile OMJob: " + e.getMessage());

      return UpdateControl.patchStatus(omJob).rescheduleAfter(requeueDelay);
    }
  }

  @Override
  public ErrorStatusUpdateControl<OMJobResource> updateErrorStatus(
      OMJobResource omJob, Context<OMJobResource> context, Exception e) {
    LOG.error("Error status update for OMJob: {}", omJob.getMetadata().getName(), e);

    // Initialize managers with client from context if not already done
    if (eventPublisher == null) {
      KubernetesClient client = context.getClient();
      this.eventPublisher = new EventPublisher(client);
    }

    omJob.getStatus().transitionTo(OMJobPhase.FAILED, "Error: " + e.getMessage());

    eventPublisher.publishWarningEvent(omJob, "ReconciliationFailed", "Failed to reconcile");

    return ErrorStatusUpdateControl.patchStatus(omJob);
  }

  // Phase handlers

  private UpdateControl<OMJobResource> handlePendingPhase(OMJobResource omJob) {
    LOG.info("Handling PENDING phase for OMJob: {}", omJob.getMetadata().getName());

    // Check if main pod already exists (using selectors for robust discovery)
    final Optional<Pod> existingMainPod = podManager.findMainPod(omJob);
    final UpdateControl<OMJobResource> result;
    if (existingMainPod.isPresent()) {
      result = adoptMainPod(omJob, existingMainPod.get());
    } else if (isPastStartingDeadline(omJob, Instant.now())) {
      result = failMissedStartDeadlineUnlessStarted(omJob);
    } else {
      result = startMainPod(omJob);
    }
    return result;
  }

  private UpdateControl<OMJobResource> adoptMainPod(final OMJobResource omJob, final Pod mainPod) {
    LOG.info("Main pod already exists, transitioning to RUNNING");
    omJob.getStatus().transitionTo(OMJobPhase.RUNNING, "Main pod found");
    omJob.getStatus().setMainPodName(mainPod.getMetadata().getName());
    return UpdateControl.patchStatus(omJob).rescheduleAfter(pollingInterval);
  }

  private UpdateControl<OMJobResource> startMainPod(final OMJobResource omJob) {
    UpdateControl<OMJobResource> result;
    try {
      // Create main pod (idempotent operation - returns existing pod if it exists)
      Pod mainPod = podManager.createMainPod(omJob);

      // Update status and transition to RUNNING
      omJob.getStatus().setMainPodName(mainPod.getMetadata().getName());
      omJob.getStatus().transitionTo(OMJobPhase.RUNNING, "Main pod created");

      eventPublisher.publishNormalEvent(
          omJob,
          "MainPodCreated",
          "Created main ingestion pod: " + mainPod.getMetadata().getName());

      // Transition to RUNNING phase immediately since we have the pod
      result = UpdateControl.patchStatus(omJob).rescheduleAfter(pollingInterval);

    } catch (Exception e) {
      LOG.error("Failed to create main pod for OMJob: {}", omJob.getMetadata().getName(), e);
      omJob
          .getStatus()
          .transitionTo(OMJobPhase.FAILED, "Failed to create main pod: " + e.getMessage());
      result = UpdateControl.patchStatus(omJob);
    }
    return result;
  }

  /**
   * The label lookup reads a failed request as "no pod", so an OMJob whose main pod was created
   * just before an operator restart could look unstarted. Before failing it, look the main pod up
   * by the name it is always created with, and retry later if Kubernetes can't answer.
   */
  private UpdateControl<OMJobResource> failMissedStartDeadlineUnlessStarted(
      final OMJobResource omJob) {
    UpdateControl<OMJobResource> result;
    try {
      final Optional<Pod> mainPod = podManager.findMainPodByName(omJob);
      result =
          mainPod.isPresent() ? adoptMainPod(omJob, mainPod.get()) : failMissedStartDeadline(omJob);
    } catch (KubernetesClientException e) {
      LOG.warn(
          "OMJob {} is past its starting deadline, but its main pod could not be looked up;"
              + " retrying",
          omJob.getMetadata().getName(),
          e);
      result = UpdateControl.<OMJobResource>noUpdate().rescheduleAfter(pollingInterval);
    }
    return result;
  }

  /**
   * After an operator outage every OMJob created meanwhile would start at once, hours late and
   * mostly redundant. One first handled past its deadline fails without creating any pod, the
   * exit handler included, so recovery does not become a burst of pods either.
   */
  private UpdateControl<OMJobResource> failMissedStartDeadline(final OMJobResource omJob) {
    final String message =
        String.format(
            MESSAGE_MISSED_START_DEADLINE,
            omJob.getSpec().getStartingDeadlineSeconds(),
            secondsSinceCreation(omJob, Instant.now()));
    LOG.warn("OMJob {}: {}", omJob.getMetadata().getName(), message);
    omJob
        .getStatus()
        .transitionTo(OMJobPhase.FAILED, REASON_MISSED_START_DEADLINE + ": " + message);
    eventPublisher.publishWarningEvent(omJob, REASON_MISSED_START_DEADLINE, message);
    return UpdateControl.patchStatus(omJob);
  }

  private static boolean isPastStartingDeadline(final OMJobResource omJob, final Instant now) {
    final Integer deadlineSeconds =
        omJob.getSpec() == null ? null : omJob.getSpec().getStartingDeadlineSeconds();
    final Long ageSeconds = secondsSinceCreation(omJob, now);
    return deadlineSeconds != null
        && deadlineSeconds > 0
        && ageSeconds != null
        && ageSeconds > deadlineSeconds;
  }

  /** Seconds between the OMJob's creation and {@code now}, or null when the API gave no time. */
  private static Long secondsSinceCreation(final OMJobResource omJob, final Instant now) {
    final String creationTimestamp = omJob.getMetadata().getCreationTimestamp();
    Long ageSeconds = null;
    if (creationTimestamp != null) {
      try {
        ageSeconds = Duration.between(Instant.parse(creationTimestamp), now).getSeconds();
      } catch (DateTimeParseException e) {
        LOG.warn(
            "OMJob {} has an unreadable creationTimestamp '{}', ignoring its start deadline",
            omJob.getMetadata().getName(),
            creationTimestamp);
      }
    }
    return ageSeconds;
  }

  private UpdateControl<OMJobResource> handleRunningPhase(OMJobResource omJob) {
    LOG.info("Handling RUNNING phase for OMJob: {}", omJob.getMetadata().getName());

    // Find and check main pod status
    Optional<Pod> mainPod = podManager.findMainPod(omJob);
    if (mainPod.isEmpty()) {
      // Check how long we've been in RUNNING phase
      Instant startTime = omJob.getStatus().getStartTime();
      if (startTime != null) {
        long secondsSinceStart = Duration.between(startTime, Instant.now()).getSeconds();
        if (secondsSinceStart < 30) {
          // Pod might still be creating or there's a delay in the API
          LOG.warn(
              "Main pod not found for OMJob: {}, but only {}s since start, retrying",
              omJob.getMetadata().getName(),
              secondsSinceStart);
          return UpdateControl.<OMJobResource>noUpdate().rescheduleAfter(Duration.ofSeconds(5));
        }
      }

      LOG.error(
          "Main pod not found for OMJob: {} after timeout, transitioning to FAILED",
          omJob.getMetadata().getName());
      omJob.getStatus().transitionTo(OMJobPhase.FAILED, "Main pod not found after timeout");
      return UpdateControl.patchStatus(omJob);
    }

    Pod pod = mainPod.get();
    LOG.info(
        "Main pod {} status: Phase={}, Completed={}",
        pod.getMetadata().getName(),
        pod.getStatus() != null ? pod.getStatus().getPhase() : "null",
        podManager.isPodCompleted(pod));

    // Check if main pod has completed
    if (!podManager.isPodCompleted(pod)) {
      // Pod still running, continue monitoring
      LOG.info(
          "Main pod still running, rescheduling check in {} seconds", pollingInterval.getSeconds());
      return UpdateControl.<OMJobResource>noUpdate().rescheduleAfter(pollingInterval);
    }

    // Main pod completed - capture exit code and transition to exit handler
    Optional<Integer> exitCode = podManager.getPodExitCode(pod);
    exitCode.ifPresent(code -> omJob.getStatus().setMainPodExitCode(code));

    String message =
        String.format(
            "Main pod completed with exit code: %s",
            exitCode.map(String::valueOf).orElse("unknown"));

    omJob.getStatus().transitionTo(OMJobPhase.EXIT_HANDLER_RUNNING, message);

    eventPublisher.publishNormalEvent(omJob, "MainPodCompleted", message);

    return UpdateControl.patchStatus(omJob).rescheduleAfter(Duration.ofSeconds(1));
  }

  private UpdateControl<OMJobResource> handleExitHandlerRunningPhase(OMJobResource omJob) {
    LOG.info("Handling EXIT_HANDLER_RUNNING phase for OMJob: {}", omJob.getMetadata().getName());

    // Check if exit handler pod already exists
    Optional<Pod> existingExitPod = podManager.findExitHandlerPod(omJob);
    if (existingExitPod.isEmpty()) {
      try {
        // Create exit handler pod
        Pod exitPod = podManager.createExitHandlerPod(omJob);
        omJob.getStatus().setExitHandlerPodName(exitPod.getMetadata().getName());

        eventPublisher.publishNormalEvent(
            omJob,
            "ExitHandlerCreated",
            "Created exit handler pod: " + exitPod.getMetadata().getName());

        return UpdateControl.patchStatus(omJob).rescheduleAfter(pollingInterval);

      } catch (Exception e) {
        LOG.error(
            "Failed to create exit handler pod for OMJob: {}", omJob.getMetadata().getName(), e);
        omJob
            .getStatus()
            .transitionTo(OMJobPhase.FAILED, "Failed to create exit handler: " + e.getMessage());
        return UpdateControl.patchStatus(omJob);
      }
    }

    Pod exitPod = existingExitPod.get();

    // Check if exit handler has completed
    if (!podManager.isPodCompleted(exitPod)) {
      // Exit handler still running
      return UpdateControl.<OMJobResource>noUpdate().rescheduleAfter(pollingInterval);
    }

    // Exit handler completed - determine final status
    Optional<Integer> exitCode = podManager.getPodExitCode(exitPod);
    boolean success = exitCode.map(code -> code == 0).orElse(false);

    OMJobPhase finalPhase = success ? OMJobPhase.SUCCEEDED : OMJobPhase.FAILED;
    String message =
        String.format(
            "Exit handler completed with exit code: %s",
            exitCode.map(String::valueOf).orElse("unknown"));

    omJob.getStatus().transitionTo(finalPhase, message);

    String eventType = success ? "OMJobCompleted" : "OMJobFailed";
    eventPublisher.publishNormalEvent(omJob, eventType, message);

    // Schedule reconciliation for TTL cleanup so handleTerminalPhase runs
    // Without this, the SDK applies its max reconciliation interval (10h)
    Integer ttl = omJob.getSpec() != null ? omJob.getSpec().getTtlSecondsAfterFinished() : null;
    if (ttl != null && ttl > 0) {
      return UpdateControl.patchStatus(omJob).rescheduleAfter(Duration.ofSeconds(ttl));
    }
    return UpdateControl.patchStatus(omJob);
  }

  private UpdateControl<OMJobResource> handleTerminalPhase(OMJobResource omJob) {
    LOG.debug("Handling terminal phase for OMJob: {}", omJob.getMetadata().getName());

    // Check if cleanup is needed based on TTL
    if (omJob.shouldCleanup()) {
      LOG.info("TTL expired for OMJob: {}, cleaning up pods", omJob.getMetadata().getName());
      List<String> deletedPodNames = podManager.deletePods(omJob);
      // Finished OMJobs are reconciled again on every restart, so only report real deletions
      if (!deletedPodNames.isEmpty()) {
        eventPublisher.publishNormalEvent(
            omJob,
            REASON_RESOURCES_CLEANED_UP,
            String.format(MESSAGE_RESOURCES_CLEANED_UP, deletedPodNames.size()));
      }

      return UpdateControl.<OMJobResource>noUpdate();
    }

    // If TTL is configured but not yet expired, reschedule to clean up when it expires
    Integer ttl = omJob.getSpec() != null ? omJob.getSpec().getTtlSecondsAfterFinished() : null;
    if (ttl != null
        && ttl > 0
        && omJob.getStatus() != null
        && omJob.getStatus().getCompletionTime() != null) {
      long completionEpoch = omJob.getStatus().getCompletionTime().getEpochSecond();
      long now = System.currentTimeMillis() / 1000;
      long remaining = ttl - (now - completionEpoch);
      if (remaining > 0) {
        LOG.debug(
            "TTL not yet expired for OMJob: {}, rescheduling in {} seconds",
            omJob.getMetadata().getName(),
            remaining + 1);
        return UpdateControl.<OMJobResource>noUpdate()
            .rescheduleAfter(Duration.ofSeconds(remaining + 1));
      }
    }

    // Terminal state with no TTL - no further reconciliation needed
    return UpdateControl.<OMJobResource>noUpdate();
  }
}
