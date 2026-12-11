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

import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE;
import static org.openmetadata.schema.type.EventType.ENTITY_RESTORED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.schema.type.EventType.LOGICAL_TEST_CASE_ADDED;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;
import java.util.UUID;
import lombok.Getter;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.OpenMetadataBaseUrlConfiguration;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.resources.settings.SettingsCache;

public final class RestUtil {
  public static final String CHANGE_CUSTOM_HEADER = "X-OpenMetadata-Change";
  public static final String PENDING_CHANGE_HEADER = "X-OpenMetadata-Pending-Change";
  public static final String PENDING_CHANGE_COUNT_HEADER = "X-OpenMetadata-Pending-Change-Count";
  public static final String SIGNATURE_HEADER = "X-OM-Signature";
  public static final DateFormat DATE_TIME_FORMAT;
  public static final DateTimeFormatter DATE_FORMAT;

  static {
    // Quoted "Z" to indicate UTC, no timezone offset
    DATE_TIME_FORMAT = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'");
    DATE_TIME_FORMAT.setTimeZone(TimeZone.getTimeZone("UTC"));

    DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.of("UTC"));
  }

  private RestUtil() {}

  /** Remove trailing slash */
  private static String removeTrailingSlash(String str) {
    return str != null && str.endsWith("/") ? str.substring(0, str.length() - 1) : str;
  }

  /** Ensure string starts with a leading slash */
  private static String ensureLeadingSlash(String str) {
    return str != null && !str.isEmpty() && !str.startsWith("/") ? "/" + str : str;
  }

  public static URI getHref(UriInfo uriInfo, String collectionPath) {
    OpenMetadataApplicationConfig config = OpenMetadataApplicationConfigHolder.getInstance();
    String apiPath = removeTrailingSlash(config.getApiRootPath());
    String collPath = ensureLeadingSlash(removeTrailingSlash(collectionPath));

    return Optional.ofNullable(
            SettingsCache.getSetting(
                    SettingsType.OPEN_METADATA_BASE_URL_CONFIGURATION,
                    OpenMetadataBaseUrlConfiguration.class)
                .getOpenMetadataUrl())
        .filter(url -> !url.isBlank())
        .map(RestUtil::removeTrailingSlash)
        .map(url -> UriBuilder.fromUri(url).path(apiPath).path(collPath).build())
        .orElseGet(() -> UriBuilder.fromUri(uriInfo.getBaseUri()).path(collPath).build());
  }

  public static URI getHref(UriInfo uriInfo, String collectionPath, UUID id) {
    URI baseUri = getHref(uriInfo, collectionPath);
    return UriBuilder.fromUri(baseUri).path(id.toString()).build();
  }

  public static int compareDates(String date1, String date2) {
    return LocalDate.parse(date1, DATE_FORMAT).compareTo(LocalDate.parse(date2, DATE_FORMAT));
  }

  public static String today(int offsetDays) {
    LocalDate localDate = CommonUtil.getDateByOffset(LocalDate.now(), offsetDays);
    return localDate.format(DATE_FORMAT);
  }

  public static void validateCursors(String before, String after) {
    if (before != null && after != null) {
      throw new IllegalArgumentException("Only one of before or after query parameter allowed");
    }
  }

  public static String encodeCursor(String cursor) {
    return cursor == null
        ? null
        : Base64.getUrlEncoder().encodeToString(cursor.getBytes(StandardCharsets.UTF_8));
  }

  public static String decodeCursor(String cursor) {
    return cursor == null || cursor.isEmpty()
        ? null
        : new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
  }

  public static class PutResponse<T> {
    @Getter private T entity;
    private ChangeEvent changeEvent;
    @Getter private final Response.Status status;
    @Getter private final EventType changeType;
    @Getter private UUID pendingChangeRequestId;

    /**
     * Response.Status.CREATED when PUT operation creates a new entity or Response.Status.OK when PUT operation updates
     * a new entity
     */
    public PutResponse(Response.Status status, T entity, EventType changeType) {
      this.entity = entity;
      this.status = status;
      this.changeType = changeType;
    }

    /** When PUT response updates an entity */
    public PutResponse(Response.Status status, ChangeEvent changeEvent, EventType changeType) {
      this.changeEvent = changeEvent;
      this.status = status;
      this.changeType = changeType;
    }

    public PutResponse<T> withPendingChangeRequestId(UUID changeRequestId) {
      this.pendingChangeRequestId = changeRequestId;
      return this;
    }

    public Response toResponse() {
      ResponseBuilder responseBuilder =
          Response.status(status).header(CHANGE_CUSTOM_HEADER, changeType);
      if (pendingChangeRequestId != null) {
        responseBuilder.header(PENDING_CHANGE_HEADER, pendingChangeRequestId.toString());
      }
      if (changeType.equals(ENTITY_CREATED)
          || changeType.equals(ENTITY_UPDATED)
          || changeType.equals(ENTITY_NO_CHANGE)
          || changeType.equals(ENTITY_RESTORED)
          || changeType.equals(LOGICAL_TEST_CASE_ADDED)) {
        return responseBuilder.entity(entity).build();
      } else {
        return responseBuilder.entity(changeEvent).build();
      }
    }
  }

  public record PatchResponse<T>(
      Status status, T entity, EventType changeType, UUID pendingChangeRequestId) {
    public PatchResponse(Status status, T entity, EventType changeType) {
      this(status, entity, changeType, null);
    }

    public Response toResponse() {
      ResponseBuilder responseBuilder =
          Response.status(status).header(CHANGE_CUSTOM_HEADER, changeType.value()).entity(entity);
      if (pendingChangeRequestId != null) {
        responseBuilder.header(PENDING_CHANGE_HEADER, pendingChangeRequestId.toString());
      }
      // EntityInterface is an optional capability of T; the ETag applies when the body is an
      // entity.
      if (entity instanceof EntityInterface<?> entityInterface) {
        EntityETag.addETagHeader(responseBuilder, entityInterface);
      }
      return responseBuilder.build();
    }
  }

  /** Keeps the stored entity available to change events while serializing only the masked view. */
  public record MaskedEntity<T extends EntityInterface<?>>(@JsonIgnore T original, T masked) {
    @JsonValue
    public T serializedEntity() {
      return masked;
    }
  }

  public record DeleteResponse<T>(T entity, EventType changeType) {
    public Response toResponse() {
      ResponseBuilder responseBuilder =
          Response.status(Status.OK).header(CHANGE_CUSTOM_HEADER, changeType.value());
      return responseBuilder.entity(entity).build();
    }
  }

  public static void validateTimestampMilliseconds(Long timestamp) {
    if (timestamp == null) {
      throw new IllegalArgumentException("Timestamp is required");
    }
    // check if timestamp has 12 or more digits
    // timestamp ms between 2001-09-09 and 2286-11-20 will have 13 digits
    // timestamp ms between 1973-03-03 and 2001-09-09 will have 12 digits
    boolean isMilliseconds = String.valueOf(timestamp).length() >= 12;
    if (!isMilliseconds) {
      throw new BadRequestException(
          String.format(
              "Timestamp %s is not valid, it should be in milliseconds since epoch", timestamp));
    }
  }

  public static String normalizeQuotes(String input) {
    return input.replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'');
  }

  public static List<String> extractJsonObjects(String input) {
    List<String> jsonObjects = new ArrayList<>();
    int i = 0;

    while (i < input.length()) {
      int start = input.indexOf('{', i);
      if (start == -1) break;

      int end = findMatchingBrace(input, start);
      if (end == -1) break;

      jsonObjects.add(input.substring(start, end + 1));
      i = end + 1;
    }

    return jsonObjects;
  }

  public static int findMatchingBrace(String str, int start) {
    int depth = 0;
    boolean inString = false;
    boolean escape = false;

    for (int i = start; i < str.length(); i++) {
      char c = str.charAt(i);

      if (escape) {
        escape = false;
        continue;
      }

      if (c == '\\' && inString) {
        escape = true;
        continue;
      }

      if (c == '"') {
        inString = !inString;
        continue;
      }

      if (!inString) {
        if (c == '{') depth++;
        else if (c == '}') {
          depth--;
          if (depth == 0) return i;
        }
      }
    }
    return -1;
  }
}
