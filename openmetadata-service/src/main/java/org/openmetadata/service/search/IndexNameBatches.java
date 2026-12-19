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
package org.openmetadata.service.search;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits a request for many indexes into requests whose index names fit in the URL. Both engines
 * refuse a request line over 4096 bytes ({@code http.max_initial_line_length}), and a rebuild of
 * every entity type stages about ninety indexes, whose names alone are longer than that. An update
 * sent to the global alias and all of them was refused whole, so the live index missed it too.
 */
public final class IndexNameBatches {
  /** Leaves room in the request line for the API name, its parameters and the cluster's path. */
  static final int MAX_ENCODED_LENGTH = 3000;

  private static final int ENCODED_COMMA_LENGTH = 3;

  private IndexNameBatches() {}

  /** Sends one request for {@code indexes}. */
  @FunctionalInterface
  public interface Send<R> {
    R to(List<String> indexes) throws IOException;
  }

  /** {@code indexes} in order, in as few groups as fit; one group when they all do. */
  public static List<List<String>> of(final List<String> indexes) {
    final List<List<String>> batches = new ArrayList<>();
    List<String> batch = new ArrayList<>();
    int length = 0;
    for (final String index : indexes) {
      final int added = index.length() + ENCODED_COMMA_LENGTH;
      if (!batch.isEmpty() && length + added > MAX_ENCODED_LENGTH) {
        batches.add(batch);
        batch = new ArrayList<>();
        length = 0;
      }
      batch.add(index);
      length += added;
    }
    batches.add(batch);
    return batches;
  }

  /**
   * Sends one request per group and returns the answers. A group that fails does not keep the
   * others from being sent; the first failure is thrown once they have been.
   */
  public static <R> List<R> send(final List<String> indexes, final Send<R> request)
      throws IOException {
    final List<R> answers = new ArrayList<>();
    Exception failure = null;
    for (final List<String> batch : of(indexes)) {
      try {
        answers.add(request.to(batch));
      } catch (IOException | RuntimeException batchFailure) {
        if (failure == null) {
          failure = batchFailure;
        } else {
          failure.addSuppressed(batchFailure);
        }
      }
    }
    if (failure instanceof IOException ioFailure) {
      throw ioFailure;
    }
    if (failure instanceof RuntimeException runtimeFailure) {
      throw runtimeFailure;
    }
    return answers;
  }
}
