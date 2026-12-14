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

package org.openmetadata.service.alerting.channel;

import java.io.Serial;
import java.util.Optional;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.service.events.consumer.EventPublisherException;

/**
 * A send that failed once its target was reached or looked up: the status the failure left on the
 * destination, and the target's refusal when it refused. The send carries them back itself, so
 * what one send learned never mixes with another's.
 */
public final class SendFailed extends EventPublisherException {
  @Serial private static final long serialVersionUID = 1L;

  private final transient SubscriptionStatus left;
  private final transient Refusal refusal;

  public SendFailed(String message, SubscriptionStatus left, Optional<Refusal> refusal) {
    super(message);
    this.left = left;
    this.refusal = refusal.orElse(null);
  }

  public SendFailed(String message, Throwable cause, SubscriptionStatus left) {
    super(message, cause);
    this.left = left;
    this.refusal = null;
  }

  /** The status the failure left on the destination. */
  public SubscriptionStatus left() {
    return left;
  }

  /** The target's refusal, when it answered 429 or 503. */
  public Optional<Refusal> refusal() {
    return Optional.ofNullable(refusal);
  }
}
