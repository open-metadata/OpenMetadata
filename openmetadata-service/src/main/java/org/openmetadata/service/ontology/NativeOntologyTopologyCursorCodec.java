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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.macasaet.fernet.Key;
import com.macasaet.fernet.StringValidator;
import com.macasaet.fernet.Token;
import com.macasaet.fernet.TokenValidationException;
import com.macasaet.fernet.Validator;
import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.TemporalAmount;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.HmacAlgorithms;
import org.apache.commons.codec.digest.HmacUtils;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyDAO.LineagePosition;
import org.openmetadata.service.jdbi3.OntologyReferenceDAO.AxiomPosition;
import org.openmetadata.service.ontology.NativeOntologyDataGraphPager.Cursor;

/**
 * Seals a topology cursor into the opaque {@code topology.after} token with keys derived from the
 * servers' shared Fernet keys, and opens it again. The first key seals; any key opens, so rotating
 * keys keeps open cursors. Cursors do not expire, because binding revisions and the axiom position
 * check already retire stale ones.
 */
public final class NativeOntologyTopologyCursorCodec {
  private static final int MAX_LENGTH = 8192;
  private static final int VERSION = 1;
  private static final String CURSOR_KEY_LABEL = "native-ontology-topology-cursor/v1";
  private static final Key PROCESS_KEY = Key.generateKey(new SecureRandom());
  private static final Validator<String> NO_EXPIRY =
      new StringValidator() {
        @Override
        public TemporalAmount getTimeToLive() {
          return Duration.ofSeconds(Instant.MAX.getEpochSecond());
        }
      };
  private final List<Key> keys;
  private final SecureRandom random = new SecureRandom();

  NativeOntologyTopologyCursorCodec(final List<Key> keys) {
    this.keys = List.copyOf(keys);
  }

  /**
   * Derives one cursor key from each of the server's Fernet keys, in order, so no other value the
   * server seals opens as a cursor. Without a Fernet key, a key generated once for this process
   * seals cursors, so another server or a restart refuses them like any other invalid cursor.
   */
  public static NativeOntologyTopologyCursorCodec forServerKeys(final List<Key> serverKeys) {
    return new NativeOntologyTopologyCursorCodec(
        nullOrEmpty(serverKeys)
            ? List.of(PROCESS_KEY)
            : serverKeys.stream().map(NativeOntologyTopologyCursorCodec::cursorKey).toList());
  }

  static Key cursorKey(final Key serverKey) {
    final byte[] serverKeyBytes = Base64.getUrlDecoder().decode(serverKey.serialise());
    return new Key(
        new HmacUtils(HmacAlgorithms.HMAC_SHA_256, serverKeyBytes).hmac(CURSOR_KEY_LABEL));
  }

  String encode(final Cursor cursor) {
    return Token.generate(random, keys.getFirst(), JsonUtils.pojoToJson(WireCursor.of(cursor)))
        .serialise();
  }

  Cursor decode(final String token, final String digest) {
    if (token == null || token.isBlank() || token.length() > MAX_LENGTH) {
      throw invalidCursor();
    }
    try {
      return toCursor(JsonUtils.readValue(open(token), WireCursor.class), digest);
    } catch (final IllegalArgumentException
        | DateTimeException
        | TokenValidationException
        | JsonParsingException invalid) {
      throw invalidCursor();
    }
  }

  private String open(final String token) {
    return Token.fromString(token).validateAndDecrypt(keys, NO_EXPIRY);
  }

  private static BadRequestException invalidCursor() {
    return new BadRequestException("Invalid native graph topology cursor");
  }

  private static Cursor toCursor(final WireCursor cursor, final String digest) {
    if (cursor == null || !cursor.isComplete() || !digest.equals(cursor.contextDigest())) {
      throw invalidCursor();
    }
    requireUuidOrEmpty(cursor.semanticAfterId());
    requireUuidOrEmpty(cursor.lineageAfter().fromId());
    requireUuidOrEmpty(cursor.lineageAfter().toId());
    return new Cursor(
        cursor.version(),
        cursor.contextDigest(),
        new AxiomPosition("", cursor.semanticAfterId()),
        cursor.targetOffset(),
        cursor.lineageAfter(),
        cursor.semanticDone(),
        cursor.lineageDone(),
        cursor.propertyOffset(),
        cursor.propertyDigest());
  }

  private static void requireUuidOrEmpty(final String value) {
    if (!value.isEmpty()) {
      UUID.fromString(value);
    }
  }

  private record WireCursor(
      int version,
      String contextDigest,
      String semanticAfterId,
      int targetOffset,
      LineagePosition lineageAfter,
      boolean semanticDone,
      boolean lineageDone,
      int propertyOffset,
      String propertyDigest) {
    static WireCursor of(final Cursor cursor) {
      return new WireCursor(
          cursor.version(),
          cursor.contextDigest(),
          cursor.semanticAfter().id(),
          cursor.targetOffset(),
          cursor.lineageAfter(),
          cursor.semanticDone(),
          cursor.lineageDone(),
          cursor.propertyOffset(),
          cursor.propertyDigest());
    }

    boolean isComplete() {
      return version == VERSION
          && semanticAfterId != null
          && targetOffset >= 0
          && propertyOffset >= 0
          && propertyDigest != null
          && lineageAfter != null
          && lineageAfter.fromId() != null
          && lineageAfter.toId() != null
          && lineageAfter.relationType() != null;
    }
  }
}
