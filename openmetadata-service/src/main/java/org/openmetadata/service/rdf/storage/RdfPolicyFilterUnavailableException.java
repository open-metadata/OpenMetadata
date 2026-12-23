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
package org.openmetadata.service.rdf.storage;

/**
 * A scoped RDF query requires a filter that this store cannot apply. The caller reads {@link
 * #CALLER_MESSAGE}; what the deployment lacks goes to the log, the system status (Health page) and
 * the administrator who switches Knowledge Graph enforcement on.
 */
public final class RdfPolicyFilterUnavailableException extends RdfStorageUnsupportedException {
  public static final String CALLER_MESSAGE =
      "Knowledge Graph access control is not available on this deployment. Contact your"
          + " administrator.";

  /** For administrators and the log: what the connected Fuseki lacks and what to install. */
  public static final String FUSEKI_MESSAGE =
      "The connected Fuseki dataset does not advertise "
          + FusekiWriteCapabilities.POLICY_AST
          + ". Install an openmetadata/fuseki image with the policy filter enabled.";

  /** For administrators and the log, when the connected store is not Fuseki. */
  public static final String STORE_MESSAGE =
      "The connected RDF store does not support the Knowledge Graph policy filter.";

  public RdfPolicyFilterUnavailableException() {
    super(CALLER_MESSAGE);
  }

  public RdfPolicyFilterUnavailableException(final String message) {
    super(message);
  }
}
