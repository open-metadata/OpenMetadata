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

package org.openmetadata.service.rdf.inference;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;

/** Another operation holds the inference lock. */
public final class InferenceRunInProgressException extends ClientErrorException {
  public InferenceRunInProgressException() {
    this("Another operation holds the RDF inference lock. Try again once it finishes.");
  }

  public InferenceRunInProgressException(final String message) {
    super(message, Response.Status.CONFLICT);
  }
}
