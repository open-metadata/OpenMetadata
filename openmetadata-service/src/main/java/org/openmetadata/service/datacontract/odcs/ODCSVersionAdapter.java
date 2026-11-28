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

package org.openmetadata.service.datacontract.odcs;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSQualityRule;

/** Translates one published ODCS profile to and from the shared native representation. */
public interface ODCSVersionAdapter {
  String version();

  String schemaLocation();

  JsonNode write(DataContract contract, List<ODCSQualityRule> nativeRules);

  default JsonNode write(
      DataContract contract, List<ODCSQualityRule> nativeRules, ODCSExportContext context) {
    return write(contract, nativeRules);
  }

  /** Repairs recognized historical input before the shared pipeline revalidates it. */
  ODCSNormalizationResult normalizeLegacy(JsonNode source);

  /** Adapts a schema-valid wire document without changing its declared source version. */
  default JsonNode read(JsonNode document) {
    return document.deepCopy();
  }

  default JsonNode preservationView(JsonNode document) {
    return document;
  }

  default JsonNode materialize(JsonNode document, DataContract contract) {
    return document;
  }
}
