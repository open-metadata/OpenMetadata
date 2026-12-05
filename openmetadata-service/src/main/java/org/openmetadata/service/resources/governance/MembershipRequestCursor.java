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

package org.openmetadata.service.resources.governance;

import com.macasaet.fernet.Key;
import com.macasaet.fernet.Token;
import com.macasaet.fernet.TokenValidationException;
import jakarta.ws.rs.BadRequestException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.HmacAlgorithms;
import org.apache.commons.codec.digest.HmacUtils;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.KeyRing;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility.MembershipPosition;

final class MembershipRequestCursor {
  private static final String KEY_LABEL = "data-product-membership-cursor/v1";
  private static final int MAX_LENGTH = 4096;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Key PROCESS_KEY = Key.generateKey(RANDOM);
  private static final String PUBLIC_KEY =
      KeyRing.parse(KeyRing.SHIPPED_DEFAULT_KEY).keys().getFirst().serialise();

  private final List<Key> keys;

  MembershipRequestCursor(KeyRing ring) {
    final List<Key> configured =
        ring.keys().stream()
            .map(Key::serialise)
            .filter(key -> !PUBLIC_KEY.equals(key))
            .map(MembershipRequestCursor::deriveKey)
            .toList();
    // Never use the shipped public key to conceal a position on an unreadable request.
    this.keys = configured.isEmpty() ? List.of(PROCESS_KEY) : configured;
  }

  static MembershipRequestCursor forCurrentServer() {
    return new MembershipRequestCursor(KeyRing.current());
  }

  private static Key deriveKey(String encoded) {
    final byte[] bytes = Base64.getUrlDecoder().decode(encoded);
    return new Key(new HmacUtils(HmacAlgorithms.HMAC_SHA_256, bytes).hmac(KEY_LABEL));
  }

  String encode(MembershipPosition position, Binding binding) {
    return Token.generate(
            RANDOM, keys.getFirst(), JsonUtils.pojoToJson(new WireCursor(binding, position)))
        .serialise();
  }

  MembershipPosition decode(String after, Binding binding) {
    final MembershipPosition position;
    if (after == null || after.isEmpty()) {
      position = MembershipPosition.START;
    } else {
      position = open(after, binding);
    }
    return position;
  }

  private MembershipPosition open(String after, Binding binding) {
    if (after.length() > MAX_LENGTH) {
      throw invalidCursor();
    }
    try {
      final String payload =
          Token.fromString(after).validateAndDecrypt(keys, KeyRing.NEVER_EXPIRES);
      final WireCursor cursor = JsonUtils.readValue(payload, WireCursor.class);
      if (cursor == null
          || !binding.equals(cursor.binding())
          || cursor.position() == null
          || cursor.position().id() == null) {
        throw invalidCursor();
      }
      final MembershipPosition position = cursor.position();
      return new MembershipPosition(
          position.updatedAt(), UUID.fromString(position.id()).toString());
    } catch (IllegalArgumentException | TokenValidationException | JsonParsingException invalid) {
      throw invalidCursor();
    }
  }

  private static BadRequestException invalidCursor() {
    return new BadRequestException(
        "Invalid membership request cursor; restart from the first page");
  }

  record Binding(UUID productId, boolean open, String caller) {}

  private record WireCursor(Binding binding, MembershipPosition position) {}
}
