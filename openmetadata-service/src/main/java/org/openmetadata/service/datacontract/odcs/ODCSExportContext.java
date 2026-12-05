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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * What an ODCS export takes from the governed asset instead of the contract: its governance labels
 * and, for an effective export, the parts it inherits.
 *
 * @param inheritance null for an export of the stored contract, which carries no inherited parts
 */
public record ODCSExportContext(String dataProduct, String domain, ODCSInheritance inheritance) {
  public static final ODCSExportContext EMPTY = new ODCSExportContext(null, null);

  public ODCSExportContext(String dataProduct, String domain) {
    this(dataProduct, domain, null);
  }

  public ODCSExportContext withInheritance(ODCSInheritance inherited) {
    return new ODCSExportContext(dataProduct, domain, inherited);
  }

  public static ODCSExportContext fromEntity(EntityInterface<?> entity, EntityReference entityRef) {
    String dataProduct = resolveDataProduct(entity, entityRef);
    String domain = resolveDomain(entity);
    return new ODCSExportContext(dataProduct, domain);
  }

  static String referenceLabel(EntityReference ref) {
    String label = null;
    if (ref != null) {
      if (!nullOrEmpty(ref.getName()) && !ref.getName().isBlank()) {
        label = ref.getName();
      } else if (!nullOrEmpty(ref.getFullyQualifiedName())) {
        label = FullyQualifiedName.unquoteName(ref.getFullyQualifiedName());
      }
    }
    return label;
  }

  private static String resolveDataProduct(EntityInterface<?> entity, EntityReference entityRef) {
    String resolved = null;
    boolean isDataProductEntity =
        entityRef != null && Entity.DATA_PRODUCT.equals(entityRef.getType());
    if (isDataProductEntity) {
      resolved =
          entity != null && !nullOrEmpty(entity.getName())
              ? entity.getName()
              : referenceLabel(entityRef);
    } else if (entity != null && !nullOrEmpty(entity.getDataProducts())) {
      resolved = joinSorted(entity.getDataProducts(), ODCSExportContext::referenceLabel);
    }
    return resolved;
  }

  private static String resolveDomain(EntityInterface<?> entity) {
    return entity == null || nullOrEmpty(entity.getDomains())
        ? null
        : joinSorted(entity.getDomains(), ODCSExportContext::domainLabel);
  }

  private static String domainLabel(EntityReference ref) {
    String label = null;
    if (ref != null) {
      String fqn = ref.getFullyQualifiedName();
      if (!nullOrEmpty(fqn)) {
        String[] parts = FullyQualifiedName.split(fqn);
        label =
            parts.length > 1
                ? Arrays.stream(parts)
                    .map(FullyQualifiedName::unquoteName)
                    .collect(Collectors.joining("."))
                : referenceLabel(ref);
      } else {
        label = referenceLabel(ref);
      }
    }
    return label;
  }

  private static String joinSorted(
      List<EntityReference> refs, Function<EntityReference, String> extractor) {
    String joined =
        listOrEmpty(refs).stream()
            .map(extractor)
            .filter(Objects::nonNull)
            .filter(value -> !value.isBlank())
            .distinct()
            .sorted()
            .collect(Collectors.joining(", "));
    return joined.isEmpty() ? null : joined;
  }
}
