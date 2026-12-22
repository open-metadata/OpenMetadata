/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.fernet;

import static org.openmetadata.service.exception.CatalogExceptionMessage.FERNET_KEY_NULL;
import static org.openmetadata.service.exception.CatalogExceptionMessage.FIELD_ALREADY_TOKENIZED;
import static org.openmetadata.service.exception.CatalogExceptionMessage.FIELD_NOT_TOKENIZED;

import com.google.common.annotations.VisibleForTesting;
import com.macasaet.fernet.Key;
import com.macasaet.fernet.Token;
import java.util.List;
import java.util.Optional;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.fernet.FernetConfiguration;
import org.openmetadata.service.OpenMetadataApplicationConfig;

@Slf4j
public class Fernet {
  private static final Fernet instance = new Fernet();
  private static final String DEFAULT_KEY_WARNING =
      "The first Fernet key is the default shipped with OpenMetadata. Move to a key of your own"
          + " as docs/fernet-key-rotation.md describes.";
  private static final String RETIRING_DEFAULT_KEY_WARNING =
      "The Fernet keys still include the default shipped with OpenMetadata. Finish the rotation"
          + " in docs/fernet-key-rotation.md: run 'rotate-fernet-key --apply', then remove the"
          + " default key.";
  private static final String NO_KEY_WARNING =
      "No Fernet key is configured, so secrets stored in the database are not encrypted. Set"
          + " FERNET_KEY to a key of your own.";
  private volatile KeyRing keyRing = KeyRing.NONE;
  public static final String FERNET_PREFIX = "fernet:";
  public static final String FERNET_NO_ENCRYPTION = "no_encryption_at_rest";

  private Fernet() {
    /* Private constructor for singleton */
  }

  public static Fernet getInstance() {
    return instance;
  }

  public void setFernetKey(OpenMetadataApplicationConfig config) {
    FernetConfiguration fernetConfiguration = config.getFernetConfiguration();
    if (fernetConfiguration != null
        && !FERNET_NO_ENCRYPTION.equals(fernetConfiguration.getFernetKey())) {
      setFernetKey(fernetConfiguration.getFernetKey());
    }
    getKeyWarning().ifPresent(LOG::error);
  }

  @VisibleForTesting
  public void setFernetKey(String fernetKey) {
    if (fernetKey != null) {
      KeyRing parsed = KeyRing.parse(fernetKey);
      this.keyRing = parsed;
      LOG.info("Fernet keys: {}", parsed.describe());
    } else {
      this.keyRing = KeyRing.NONE;
    }
  }

  KeyRing keyRing() {
    return keyRing;
  }

  /** The configured keys, primary first, or null when no key is set. */
  public List<Key> getCachedKeys() {
    KeyRing ring = keyRing;
    return ring.size() == 0 ? null : ring.keys();
  }

  public boolean isKeyDefined() {
    return keyRing.size() > 0;
  }

  /** Why the configured keys do not protect stored secrets, when they do not. */
  public Optional<String> getKeyWarning() {
    KeyRing ring = keyRing;
    String warning = ring.size() == 0 ? NO_KEY_WARNING : null;
    if (ring.holdsTheShippedDefault()) {
      warning = RETIRING_DEFAULT_KEY_WARNING;
    }
    if (ring.isPrimaryTheShippedDefault()) {
      warning = DEFAULT_KEY_WARNING;
    }
    return Optional.ofNullable(warning);
  }

  public String encrypt(@NonNull String secret) {
    if (secret.startsWith(FERNET_PREFIX)) {
      throw new IllegalArgumentException(FIELD_ALREADY_TOKENIZED);
    }
    KeyRing ring = keyRing;
    if (ring.size() > 0) {
      return ring.seal(secret);
    }
    throw new IllegalArgumentException(FERNET_KEY_NULL);
  }

  public static boolean isTokenized(String tokenized) {
    return tokenized != null && tokenized.startsWith(FERNET_PREFIX);
  }

  public String decrypt(String tokenized) {
    KeyRing ring = keyRing;
    if (ring.size() == 0) {
      throw new IllegalArgumentException(FERNET_KEY_NULL);
    }
    if (tokenized != null && tokenized.startsWith(FERNET_PREFIX)) {
      String str = tokenized.split(FERNET_PREFIX, 2)[1];
      Token token = Token.fromString(str);
      return token.validateAndDecrypt(ring.keys(), KeyRing.NEVER_EXPIRES);
    }
    throw new IllegalArgumentException(FIELD_NOT_TOKENIZED);
  }

  /**
   * Decrypts a value with the primary key only, the one {@link #encrypt} uses. A value encrypted
   * with an older key of a rotation list does not decrypt here.
   */
  public String decryptWithPrimaryKey(String tokenized) {
    KeyRing ring = keyRing;
    if (ring.size() == 0) {
      throw new IllegalArgumentException(FERNET_KEY_NULL);
    }
    if (!isTokenized(tokenized)) {
      throw new IllegalArgumentException(FIELD_NOT_TOKENIZED);
    }
    Token token = Token.fromString(tokenized.split(FERNET_PREFIX, 2)[1]);
    return token.validateAndDecrypt(ring.keys().getFirst(), KeyRing.NEVER_EXPIRES);
  }

  /** Decrypts value without throwing an Exception in case it is not a Fernet encrypted value */
  public String decryptIfApplies(String value) {
    return Fernet.isTokenized(value) ? decrypt(value) : value;
  }

  /** Encrypt value without throwing an Exception in case it is not encrypted */
  public String encryptIfApplies(@NonNull String secret) {
    return isTokenized(secret) ? secret : encrypt(secret);
  }
}
