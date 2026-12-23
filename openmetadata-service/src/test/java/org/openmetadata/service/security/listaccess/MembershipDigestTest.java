package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MembershipDigestTest {
  /** The OpenMetadata Fuseki extension's {@code MembershipDigestTest} pins the same vector. */
  @Test
  void matchesTheVectorSharedWithFuseki() {
    assertEquals(
        "7a70c782c5d30f61a8f57b905eaa11c41ec8ffeafaa3a0e99c4fca60044a28d4",
        MembershipDigest.of(
            List.of(
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"))));
  }

  @Test
  void digestsTheEmptySetAsTheEmptyString() {
    assertEquals(
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        MembershipDigest.of(Set.of()));
  }
}
