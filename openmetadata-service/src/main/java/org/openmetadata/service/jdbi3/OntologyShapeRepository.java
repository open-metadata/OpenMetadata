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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyShapeRules;
import org.openmetadata.service.resources.ontology.OntologyShapeResource;

@Repository
public class OntologyShapeRepository extends OntologyEntityRepository<OntologyShape> {
  public OntologyShapeRepository() {
    super(
        Entity.ONTOLOGY_SHAPE,
        OntologyShape.class,
        Entity.getCollectionDAO().ontologyShapeDAO(),
        OntologyShapeResource.COLLECTION_PATH,
        "ontology,targetConcept,severity,constraints");
  }

  @Override
  protected void validateDefinition(final OntologyShape entity) {
    requireAbsoluteIri(entity.getTargetConcept(), "targetConcept");
    if (entity.getSeverity() == null) {
      entity.setSeverity(OntologyShapeSeverity.VIOLATION);
    }
    entity.setConstraints(List.copyOf(listOrEmpty(entity.getConstraints())));
    OntologyShapeRules.requireValid(entity);
  }
}
