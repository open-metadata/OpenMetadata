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

package org.openmetadata.service.util;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.PreconditionFailedException;

/**
 * Utility class for generating and validating ETags for entities.
 * ETags are used for optimistic concurrency control to prevent lost updates
 * in concurrent modification scenarios.
 */
@Slf4j
public class EntityETag {

  public static final String ETAG_HEADER = "ETag";
  public static final String IF_MATCH_HEADER = "If-Match";
  public static final String IF_NONE_MATCH_HEADER = "If-None-Match";

  private static final String ETAG_PREFIX = "\"";
  private static final String ETAG_SUFFIX = "\"";
  private static final String WEAK_PREFIX = "W/";

  /**
   * Generate a strong ETag for an entity from a hash of its serialized representation.
   *
   * <p>An ETag must change whenever the representation the client would receive changes (RFC 7232
   * §2.3). Hashing only {@code version}+{@code updatedAt} is not enough: relationship-only
   * mutations — {@code updateVote}, {@code addFollower}/{@code removeFollower},
   * {@code DataContractRepository.updateLatestResult} — rewrite the response body (e.g. the
   * {@code votes} block) without bumping either field. A version-based ETag therefore stayed
   * constant across such a mutation, so a conditional GET was wrongly answered {@code 304 Not
   * Modified} and the client rendered the stale pre-mutation body (the up/down vote regression).
   * Hashing the serialized entity ties the ETag to the exact bytes returned.
   *
   * @param entity The entity to generate ETag for
   * @return quoted strong ETag, or {@code null} if entity is null
   */
  public static String generateETag(EntityInterface<?> entity) {
    String etag = null;
    if (entity != null) {
      etag = ETAG_PREFIX + generateHash(fingerprint(entity)) + ETAG_SUFFIX;
    }
    return etag;
  }

  /**
   * Content the ETag hashes: the serialized entity. Falls back to {@code version}+{@code updatedAt}
   * if serialization fails, so a serializer hiccup degrades to the old ETag rather than failing the
   * response this decorates.
   *
   * <p>Best-effort cache-validation key, not a canonical digest: it relies on the entity serializing
   * in a stable field/element order across requests. If a map-typed field or a DB-ordered collection
   * ever serializes differently for otherwise-identical state, the ETag differs and the conditional
   * GET is answered {@code 200} with the full body instead of {@code 304} — a missed optimization,
   * never a stale or incorrect body. OpenMetadata map fields (e.g. {@code extension}) deserialize
   * into order-preserving structures, so this stays stable in practice.
   */
  private static String fingerprint(EntityInterface<?> entity) {
    String result;
    try {
      result = JsonUtils.pojoToJson(entity);
    } catch (JsonParsingException e) {
      LOG.warn(
          "ETag falling back to version+updatedAt; entity {} failed to serialize: {}",
          entity.getId(),
          e.getMessage());
      result = entity.getVersion() + "-" + entity.getUpdatedAt();
    }
    return result;
  }

  /**
   * Generate a weak ETag that only considers the version.
   * Weak ETags are prefixed with W/ and are useful when byte-for-byte equality is not required.
   *
   * <p>This is the validator clients should send on {@code If-Match} for optimistic-concurrency
   * writes, because it does not depend on which {@code fields} projection the client fetched — see
   * {@link #validateETag}. Its exact rendering is therefore a cross-language contract that
   * non-Java clients reproduce locally; {@code EntityETagTest} pins it.
   *
   * @param entity The entity to generate weak ETag for
   * @return Weak ETag string in format W/"version"
   */
  public static String generateWeakETag(EntityInterface<?> entity) {
    if (entity == null) {
      return null;
    }

    return WEAK_PREFIX + ETAG_PREFIX + entity.getVersion() + ETAG_SUFFIX;
  }

  /**
   * Validate if the provided ETag matches the entity's current ETag.
   * If validation is enabled and ETags don't match, throws PreconditionFailedException.
   *
   * <p><b>Conditional writes must send the weak validator</b> {@code W/"<version>"} (see
   * {@link #generateWeakETag}). The strong ETag hashes the serialized entity, and {@code entity}
   * here is the copy a PATCH loaded with the repository's {@code patchFields} — a different
   * projection from the one a GET published the ETag for. So a client that faithfully echoes the
   * strong ETag from its own read still fails this check, no matter how correctly it stored it.
   * The version is projection-independent and bumps on every update, which is what makes it a
   * usable precondition. Callers relying on this: {@code patch_mixin._entity_etag} in the Python
   * ingestion client.
   *
   * @param ifMatchHeader The If-Match header value from the request
   * @param entity The current entity
   * @param enforceETag Whether to enforce ETag validation (optional for backward compatibility)
   * @throws PreconditionFailedException if ETags don't match and enforcement is enabled
   */
  public static void validateETag(
      String ifMatchHeader, EntityInterface<?> entity, boolean enforceETag) {
    LOG.debug(
        "validateETag called - ifMatchHeader: {}, enforceETag: {}, entity: {}",
        ifMatchHeader,
        enforceETag,
        entity.getId());

    if (enforceETag && !nullOrEmpty(ifMatchHeader)) {
      final List<String> validators =
          Arrays.stream(ifMatchHeader.split(",")).map(String::trim).toList();
      if (!validators.contains("*") && !validators.contains(generateWeakETag(entity))) {
        validateStrongETag(ifMatchHeader, validators, entity);
      }
    }
  }

  private static void validateStrongETag(
      final String ifMatchHeader, final List<String> validators, final EntityInterface<?> entity) {
    final String currentETag = generateETag(entity);
    if (!validators.contains(currentETag)) {
      LOG.warn(
          "ETag mismatch for entity {}. Expected: {}, Provided: {}",
          entity.getId(),
          currentETag,
          ifMatchHeader);
      throw new PreconditionFailedException(
          "The entity has been modified. Current ETag: "
              + currentETag
              + ". Please refresh and retry with the latest version.");
    }
  }

  /**
   * Generate SHA-256 hash of the input string
   *
   * @param input The string to hash
   * @return Hex string representation of the hash
   */
  private static String generateHash(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));

      // Convert to hex string
      StringBuilder hexString = new StringBuilder();
      for (byte b : hash) {
        String hex = Integer.toHexString(0xff & b);
        if (hex.length() == 1) {
          hexString.append('0');
        }
        hexString.append(hex);
      }

      // Return first 16 characters for brevity
      return hexString.substring(0, 16);
    } catch (NoSuchAlgorithmException e) {
      LOG.error("SHA-256 algorithm not available", e);
      // Fallback to simple string
      return input.replace("-", "");
    }
  }

  /**
   * Check if ETag validation should be enforced based on configuration
   * This can be extended to read from configuration files
   *
   * @return true if ETag validation should be enforced
   */
  public static boolean isETagEnforcementEnabled() {
    // TODO: Read from configuration
    // For now, return false for backward compatibility
    return false;
  }
}
