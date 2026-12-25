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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.openmetadata.sdk.exception.IngestionRunnerUnavailableException;
import org.openmetadata.sdk.exception.WebServiceException;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunPort.Start;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep.Pass;
import org.openmetadata.service.jdbi3.DeadlockRetry;

/**
 * One pass of a node that starts a run and waits for it: tries to start the run until it starts,
 * then reads how it went, until it ends or the node's timeout has gone by since its first pass. A
 * run not started by then is never started. Passes back off: the first wait is 30 s and each one
 * doubles up to 5 min, cut at the deadline, so the node still fails at its timeout. Another system
 * that does not answer is asked again on the next pass; every call it gets is safe to repeat.
 */
@Slf4j
public final class RunningStep {
  static final Duration FIRST_WAIT = Duration.ofSeconds(30);
  static final Duration LONGEST_WAIT = Duration.ofMinutes(5);

  private final RunPort port;
  private final LongSupplier clock;

  public RunningStep(RunPort port) {
    this(port, System::currentTimeMillis);
  }

  RunningStep(RunPort port, LongSupplier clock) {
    this.port = port;
    this.clock = clock;
  }

  public Pass pass(NodeRun run) {
    long now = clock.getAsLong();
    long deadline = deadline(run, now);
    boolean open = now < deadline;
    Optional<Boolean> outcome;
    try {
      outcome = outcome(run, now, open).or(() -> open ? Optional.empty() : Optional.of(false));
      outcome.ifPresent(succeeded -> port.onDone(run, succeeded));
    } catch (RuntimeException failure) {
      if (!open || !isRemoteFailure(failure)) {
        throw failure;
      }
      LOG.warn(
          "[GovernanceWorkflows] Another system did not answer, trying again later: {}",
          failure.getMessage());
      outcome = Optional.empty();
    }
    return outcome
        .<Pass>map(Pass.Done::new)
        .orElseGet(() -> new Pass.Wait(nextWait(run, deadline - now)));
  }

  private Optional<Boolean> outcome(NodeRun run, long now, boolean open) {
    Optional<Long> startedAt = run.startedAt();
    Optional<Boolean> outcome = Optional.empty();
    if (startedAt.isPresent()) {
      outcome =
          port.waitsForCompletion(run)
              ? port.outcomeSince(run, startedAt.get())
              : Optional.of(true);
    } else if (open) {
      outcome = afterStart(run, now, port.start(run));
    }
    return outcome;
  }

  /** Another system that was not reached, answered 503 or timed out, rather than the database. */
  private static boolean isRemoteFailure(RuntimeException failure) {
    return !DeadlockRetry.isTransient(failure)
        && ExceptionUtils.getThrowableList(failure).stream().anyMatch(RunningStep::isNoAnswer);
  }

  private static boolean isNoAnswer(Throwable link) {
    return switch (link) {
      case SocketTimeoutException timeout -> true;
      case HttpTimeoutException timeout -> true;
      case IngestionRunnerUnavailableException notReached -> true;
      case WebServiceException web -> isUnavailable(web.getResponse());
      case WebApplicationException web -> isUnavailable(web.getResponse());
      default -> false;
    };
  }

  private static boolean isUnavailable(Response response) {
    return response != null
        && response.getStatus() == Response.Status.SERVICE_UNAVAILABLE.getStatusCode();
  }

  private long deadline(NodeRun run, long now) {
    return run.deadline()
        .orElseGet(
            () -> {
              long deadline = now + port.timeoutMillis(run);
              run.deadline(deadline);
              return deadline;
            });
  }

  private Optional<Boolean> afterStart(NodeRun run, long now, Start start) {
    if (start == Start.STARTED) {
      run.startedAt(now);
    }
    return switch (start) {
      case STARTED -> port.waitsForCompletion(run) ? Optional.empty() : Optional.of(true);
      case NOT_YET -> Optional.empty();
      case NOT_NEEDED -> Optional.of(true);
    };
  }

  // Whole seconds, at least one: a timer reads the interval as an ISO-8601 duration.
  static Duration nextWait(NodeRun run, long untilDeadlineMillis) {
    Duration doubled =
        run.interval().map(last -> min(last.multipliedBy(2), LONGEST_WAIT)).orElse(FIRST_WAIT);
    long seconds = Math.max(1, Math.ceilDiv(untilDeadlineMillis, 1000));
    return min(doubled, Duration.ofSeconds(seconds));
  }

  private static Duration min(Duration a, Duration b) {
    return a.compareTo(b) <= 0 ? a : b;
  }
}
