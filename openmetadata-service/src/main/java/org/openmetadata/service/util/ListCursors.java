package org.openmetadata.service.util;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.openmetadata.service.fernet.Fernet;

/**
 * Cursors of a listing whose rows are filtered per caller. They are sealed with the server's
 * Fernet key; where no key is configured they stay plain. A listing checked row by row builds its
 * cursors from the rows it returns and takes back only sealed cursors; a listing that is not
 * checked row by row, such as an exact scope or a registry listing, keeps plain cursors and
 * accepts them (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies).
 */
public final class ListCursors {
  private static final String SEALED_PREFIX = "s.";

  private ListCursors() {}

  public static String seal(String cursor) {
    Fernet fernet = Fernet.getInstance();
    if (cursor == null || !fernet.isKeyDefined()) {
      return cursor;
    }
    return SEALED_PREFIX
        + Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(fernet.encrypt(cursor).getBytes(StandardCharsets.UTF_8));
  }

  /** Whether cursors are sealed here: an encryption key is configured. */
  public static boolean sealsCursors() {
    return Fernet.getInstance().isKeyDefined();
  }

  /** Whether {@code cursor} was sealed by {@link #seal} rather than written in plain. */
  public static boolean isSealed(String cursor) {
    return cursor != null && cursor.startsWith(SEALED_PREFIX);
  }

  /**
   * The plain cursor a sealed one stands for. While cursors are sealed, a listing that seals its
   * cursors takes back only sealed ones; a plain cursor is refused.
   */
  public static String unsealIssued(final String cursor) {
    if (cursor != null && !cursor.isEmpty() && sealsCursors() && !isSealed(cursor)) {
      throw new IllegalArgumentException("Invalid paging cursor");
    }
    return unseal(cursor);
  }

  /** The plain cursor a sealed one stands for; any other cursor is returned as it is. */
  public static String unseal(String cursor) {
    if (cursor == null || !cursor.startsWith(SEALED_PREFIX)) {
      return cursor;
    }
    try {
      String token =
          new String(
              Base64.getUrlDecoder().decode(cursor.substring(SEALED_PREFIX.length())),
              StandardCharsets.UTF_8);
      return Fernet.getInstance().decrypt(token);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Invalid paging cursor");
    }
  }
}
