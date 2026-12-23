package org.openmetadata.service.resources.dqtests;

import org.openmetadata.service.resources.dqtests.TestCaseRowAuthorization.ScanPosition;
import org.openmetadata.service.util.ListCursors;
import org.openmetadata.service.util.RestUtil;

/** Continuation for an incident listing that checks permissions after reading a batch. */
final class IncidentListCursor {
  private static final String PREFIX = "incident-v1|";

  private IncidentListCursor() {}

  static String decode(final String cursor) {
    return RestUtil.decodeCursor(ListCursors.unseal(cursor));
  }

  static boolean isScoped(final String decoded) {
    return decoded != null && decoded.startsWith(PREFIX);
  }

  static ScanPosition position(final String decoded, final String scope) {
    final ScanPosition position;
    if (isScoped(decoded)) {
      final String[] fields = decoded.substring(PREFIX.length()).split("\\|", -1);
      if (fields.length != 4 || !scope.equals(fields[0])) {
        throw new IllegalArgumentException("Incident cursor does not match the listing");
      }
      position =
          new ScanPosition(
              Integer.parseInt(fields[1]),
              Integer.parseInt(fields[2]),
              Integer.parseInt(fields[3]));
    } else {
      position = ScanPosition.start(decoded == null ? 0 : Integer.parseInt(decoded));
    }
    return position;
  }

  static String encode(final String scope, final ScanPosition position) {
    return ListCursors.seal(
        RestUtil.encodeCursor(
            PREFIX
                + scope
                + "|"
                + position.rowOffset()
                + "|"
                + position.readableBefore()
                + "|"
                + position.requestedOffset()));
  }
}
