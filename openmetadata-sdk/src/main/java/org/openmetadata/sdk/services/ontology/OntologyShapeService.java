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

package org.openmetadata.sdk.services.ontology;

import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.data.ImportOntologyShapes;
import org.openmetadata.schema.api.data.OntologyShapeImportResult;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.EntityServiceBase;

/** Typed SDK client for ontology shapes and their SHACL import. */
public final class OntologyShapeService extends EntityServiceBase<OntologyShape> {
  public OntologyShapeService(final HttpClient httpClient) {
    super(httpClient, "/v1/ontologyShapes");
  }

  public OntologyShape create(final CreateOntologyShape request) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.POST, basePath, request, OntologyShape.class);
  }

  public OntologyShape upsert(final CreateOntologyShape request) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.PUT, basePath, request, OntologyShape.class);
  }

  public OntologyShapeImportResult importShapes(final ImportOntologyShapes request)
      throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.POST, basePath + "/import", request, OntologyShapeImportResult.class);
  }

  @Override
  protected Class<OntologyShape> getEntityClass() {
    return OntologyShape.class;
  }
}
