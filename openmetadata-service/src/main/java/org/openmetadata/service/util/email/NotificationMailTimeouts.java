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

package org.openmetadata.service.util.email;

import java.time.Duration;

/**
 * How long an alert email waits on the mail server. The alert waits longer for an email's outcome
 * than the mail library waits on a silent server, so a silent server is the library's verdict, a
 * connection that timed out, which slows that server down, rather than the alert's wait running
 * out (ADR:2026-12-09-alert-targets-are-paced-per-channel-type).
 */
public final class NotificationMailTimeouts {
  /** The mail library's own wait on a mail server that does not answer. */
  public static final Duration SESSION = Duration.ofSeconds(20);

  /** How long an alert waits for an email's outcome; a slower answer is a failed send. */
  public static final Duration OUTCOME = SESSION.plusSeconds(10);

  private NotificationMailTimeouts() {}
}
