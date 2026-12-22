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

import java.util.Optional;

/**
 * What a node that starts a run and waits for it tells {@link RunningStep}. It never sees the
 * deadline, the backoff, the started-at time or the timer.
 */
public interface RunPort {

  /** How an attempt to start the run went. */
  enum Start {
    STARTED,
    /** Not started yet, such as an app still running for someone else: try again later. */
    NOT_YET,
    /** The node has no run to start; it succeeds. */
    NOT_NEEDED
  }

  /** Asks once for the run to start. */
  Start start(NodeRun run);

  /** How the run started at {@code startedAt} went: empty while it goes on. */
  Optional<Boolean> outcomeSince(NodeRun run, long startedAt);

  /** How long after its first pass the node fails if the run has not ended. */
  long timeoutMillis(NodeRun run);

  /** Whether the node waits for the run to end, or succeeds once it has started. */
  boolean waitsForCompletion(NodeRun run);

  /** Called once the node is done, whatever the outcome. */
  default void onDone(NodeRun run, boolean succeeded) {}
}
