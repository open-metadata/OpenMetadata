package org.openmetadata.service.alerting.delivery;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

/**
 * A send that got no answer from its target in time: its connect or its read timed out, its whole
 * exchange ran past its deadline, or the mail library timed out on the mail server. Such a target
 * is slowed down as one that refuses is, so its alert waits for it without holding a worker,
 * instead of holding one for every event's timeout. A send that failed fast, as on a refused
 * connection, an unknown host or no route, held no worker: it fails that event for that target
 * and slows nothing, so one mistyped address never slows its alert's other destinations. A target
 * that answered, even with an error, is not slowed either.
 */
final class NoAnswer {
  private static final int DEEPEST_CAUSE = 10;

  private NoAnswer() {}

  static boolean in(Throwable failure) {
    boolean found = false;
    Throwable cause = failure;
    for (int depth = 0; cause != null && !found && depth < DEEPEST_CAUSE; depth++) {
      found = isNoAnswer(cause);
      cause = cause.getCause();
    }
    return found;
  }

  private static boolean isNoAnswer(Throwable cause) {
    return cause instanceof SocketTimeoutException
        || cause instanceof HttpTimeoutException
        || cause instanceof TimeoutException;
  }
}
