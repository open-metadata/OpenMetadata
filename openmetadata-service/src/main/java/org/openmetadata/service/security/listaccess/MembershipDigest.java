package org.openmetadata.service.security.listaccess;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The member digest of an {@code OWNER_IN_TEAM} leaf: lowercase hex SHA-256 of the distinct,
 * lowercased, sorted member user ids joined by a newline. Fuseki digests the members its graph holds
 * the same way and uses them only when the two match.
 * ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id
 */
final class MembershipDigest {
  private MembershipDigest() {}

  static String of(Collection<UUID> userIds) {
    String canonical =
        userIds.stream()
            .map(id -> id.toString().toLowerCase(Locale.ROOT))
            .distinct()
            .sorted()
            .collect(Collectors.joining("\n"));
    return HexFormat.of().formatHex(sha256().digest(canonical.getBytes(StandardCharsets.UTF_8)));
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every Java platform", e);
    }
  }
}
