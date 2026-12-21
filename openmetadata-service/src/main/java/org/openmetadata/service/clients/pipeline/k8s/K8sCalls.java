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
package org.openmetadata.service.clients.pipeline.k8s;

import io.kubernetes.client.openapi.ApiException;

/** How the client and its run helpers call the Kubernetes API: each call retried while transient. */
@FunctionalInterface
interface K8sCalls {
  int HTTP_NOT_FOUND = 404;
  int HTTP_CONFLICT = 409;
  // An ApiException built from an IOException: the request may have been written, unanswered.
  int NO_ANSWER = 0;

  <T> T withRetry(Call<T> call) throws ApiException;

  /**
   * Creates an object named after a one-off run. A create retried after a server error may find its
   * first attempt already written and get 409, and a create whose connection drops before the answer
   * may have written it too. The name is unique to the run, so an object found is this run's, and it
   * is read back in place of the create's answer.
   */
  default <T> T createOrReadBack(Call<T> create, Call<T> readExisting) throws ApiException {
    T created;
    try {
      created = withRetry(create);
    } catch (ApiException e) {
      if (e.getCode() != HTTP_CONFLICT && e.getCode() != NO_ANSWER) {
        throw e;
      }
      created = readBack(readExisting, e);
    }
    return created;
  }

  /** Reads back the object a failed create may have written; if that fails too, the create's. */
  private <T> T readBack(Call<T> readExisting, ApiException createFailure) throws ApiException {
    try {
      return withRetry(readExisting);
    } catch (ApiException readFailure) {
      createFailure.addSuppressed(readFailure);
      throw createFailure;
    }
  }

  /** Runs {@code delete}, treating an object already gone as deleted. */
  static void deleteIfExists(Action delete) throws ApiException {
    try {
      delete.run();
    } catch (ApiException e) {
      if (e.getCode() != HTTP_NOT_FOUND) {
        throw e;
      }
    }
  }

  /** A Kubernetes API call that can throw {@link ApiException}. */
  @FunctionalInterface
  interface Call<T> {
    T execute() throws ApiException;
  }

  /** A Kubernetes API call made for its effect alone. */
  @FunctionalInterface
  interface Action {
    void run() throws ApiException;
  }
}
