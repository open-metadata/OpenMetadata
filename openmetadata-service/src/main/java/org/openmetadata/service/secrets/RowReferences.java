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

package org.openmetadata.service.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.MoveNamespaces.Side;
import org.openmetadata.service.secrets.SecretHolder.StoredRow;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;
import org.openmetadata.service.secrets.StoredReferences.StoredReference;

/**
 * The references one stored row holds, measured against the namespace a run moves from. A
 * reference counts where it sits, not only what it names: the same {@code secret:} text in a field
 * the schema does not describe, such as a description, is never moved or re-pointed.
 */
final class RowReferences {
  private static final String PROBE = "secret-path-probe/";

  /** How a stored reference relates to the move. */
  enum Kind {
    /** The owner's own secret, in a credential field, at the id the old settings built for it. */
    OWN,
    /** Already under the current namespace. */
    CURRENT,
    /** Another owner's secret under the old namespace, held in a credential field. */
    SHARED,
    /** Under the old namespace, in a value the entity's schema does not describe. */
    UNTYPED,
    /** A path someone entered, outside both namespaces. */
    FOREIGN
  }

  /** Reads the rows of one run. */
  record Reader(
      SecretsManager manager, SecretNamespace from, MoveNamespaces namespaces, Fernet fernet) {

    /** Empty when the row's entity holds no credentials. */
    Optional<RowReferences> read(SecretHolder holder, StoredRow row) {
      return holder.inventory(row, from).map(inventory -> analyse(holder, row, inventory));
    }

    private RowReferences analyse(SecretHolder holder, StoredRow row, SecretInventory inventory) {
      List<StoredReference> references = StoredReferences.in(row.tree(), fernet);
      return new RowReferences(
          references,
          credentialPointers(holder, row, references),
          canonical(manager.ownReferences(inventory)),
          this);
    }

    /**
     * Which references sit in credential fields. Each is swapped for a probe reference and the row
     * is read through the same walk the save path uses: the probes it finds mark those fields.
     */
    private Set<String> credentialPointers(
        SecretHolder holder, StoredRow row, List<StoredReference> references) {
      Set<String> pointers = Set.of();
      if (!references.isEmpty()) {
        JsonNode probed = row.tree();
        Map<String, String> pointerByProbe = new HashMap<>();
        for (int index = 0; index < references.size(); index++) {
          String pointer = references.get(index).pointer();
          pointerByProbe.put(PROBE + index, pointer);
          StoredReferences.replace(
              probed, pointer, SecretsManager.SECRET_FIELD_PREFIX + PROBE + index);
        }
        Set<String> found =
            holder
                .inventory(new StoredRow(row.id(), probed.toString()), from)
                .map(SecretInventory::references)
                .orElse(Set.of());
        pointers =
            pointerByProbe.entrySet().stream()
                .filter(probe -> found.contains(probe.getKey()))
                .map(Map.Entry::getValue)
                .collect(Collectors.toUnmodifiableSet());
      }
      return pointers;
    }

    String canonical(String name) {
      return manager.canonicalSecretName(name);
    }

    private Set<String> canonical(Set<String> names) {
      return names.stream().map(this::canonical).collect(Collectors.toUnmodifiableSet());
    }
  }

  private final List<StoredReference> references;
  private final Set<String> credentialPointers;
  private final Set<String> ownNames;
  private final Reader reader;

  private RowReferences(
      List<StoredReference> references,
      Set<String> credentialPointers,
      Set<String> ownNames,
      Reader reader) {
    this.references = references;
    this.credentialPointers = credentialPointers;
    this.ownNames = ownNames;
    this.reader = reader;
  }

  List<StoredReference> all() {
    return references;
  }

  List<StoredReference> own() {
    return ofKind(Kind.OWN);
  }

  List<StoredReference> shared() {
    return ofKind(Kind.SHARED);
  }

  Kind kindOf(StoredReference reference) {
    String name = reader.canonical(reference.name());
    boolean inCredentialField = credentialPointers.contains(reference.pointer());
    Side side = reader.namespaces().sideOf(name);
    Kind kind;
    if (inCredentialField && ownNames.contains(name)) {
      kind = Kind.OWN;
    } else if (side == Side.OLD) {
      kind = inCredentialField ? Kind.SHARED : Kind.UNTYPED;
    } else {
      kind = side == Side.CURRENT ? Kind.CURRENT : Kind.FOREIGN;
    }
    return kind;
  }

  private List<StoredReference> ofKind(Kind kind) {
    return references.stream().filter(reference -> kindOf(reference) == kind).toList();
  }
}
