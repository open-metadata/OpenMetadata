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

package org.openmetadata.service.events;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * Links the copy of a written entity that a response shows its caller to what the write stored, so
 * the change event of the write records the stored entity and its readers are filtered one by one
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 *
 * <p>The filter that records the event runs after the resource has answered, off the request
 * thread, and is handed the response alone. So the link is kept by the identity of the copy and
 * ends when the copy does.
 */
public final class RecordedEntity {
  // Far more than the responses one server has in flight; a link past it would record the copy.
  private static final int MAX_IN_FLIGHT = 10_000;
  private static final Cache<Object, Object> RECORDED_BY_SHOWN =
      Caffeine.newBuilder().weakKeys().maximumSize(MAX_IN_FLIGHT).build();

  private RecordedEntity() {}

  /** Returns {@code shown}, the body a response carries, linked to {@code recorded}. */
  public static <T> T shownAs(final T shown, final Object recorded) {
    RECORDED_BY_SHOWN.put(shown, of(recorded));
    return shown;
  }

  /** What the write behind a response body stored: the body itself unless a copy replaced it. */
  public static Object of(final Object responseBody) {
    final Object recorded =
        responseBody == null ? null : RECORDED_BY_SHOWN.getIfPresent(responseBody);
    return recorded == null ? responseBody : recorded;
  }
}
