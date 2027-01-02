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
package org.openmetadata.service.projection;

/**
 * Tells the statements capture issues on a writing thread from the write's own. Statement budgets
 * guard what a request reads; capture's own reads and journal rows are a fixed cost per write that
 * its own tests measure.
 */
public final class CaptureStatements {
  private static final ThreadLocal<Boolean> CAPTURING = ThreadLocal.withInitial(() -> false);

  private CaptureStatements() {}

  /** Whether the statement now running on this thread was issued by capture. */
  public static boolean capturing() {
    return CAPTURING.get();
  }

  static <T> T capture(final Call<T> call) throws Exception {
    return run(true, call);
  }

  static <T> T write(final Call<T> call) throws Exception {
    return run(false, call);
  }

  private static <T> T run(final boolean capturing, final Call<T> call) throws Exception {
    final boolean outer = CAPTURING.get();
    CAPTURING.set(capturing);
    try {
      return call.call();
    } finally {
      CAPTURING.set(outer);
    }
  }

  @FunctionalInterface
  interface Call<T> {
    T call() throws Exception;
  }
}
