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

package org.openmetadata.service.ontology;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;

/**
 * What a rule of the shape check compile settles: a value, or the reason a part of a constraint
 * has no exact test. A rule that needs several facts asks for them in order with {@link #then},
 * and the first refusal is the answer.
 */
sealed interface OntologySettled<T> {
  record Value<T>(T value) implements OntologySettled<T> {}

  record Refused<T>(OntologyShapeCheckReason reason) implements OntologySettled<T> {}

  static <T> OntologySettled<T> of(final T value) {
    return new Value<>(value);
  }

  static <T> OntologySettled<T> refused(final OntologyShapeCheckReason reason) {
    return new Refused<>(reason);
  }

  /** The value when {@code holds}, and the refusal otherwise. */
  static <T> OntologySettled<T> when(
      final boolean holds, final T value, final OntologyShapeCheckReason otherwise) {
    return holds ? of(value) : refused(otherwise);
  }

  /** Every value in order, or the first refusal. */
  static <T> OntologySettled<List<T>> all(final List<OntologySettled<T>> settled) {
    final List<T> values = new ArrayList<>();
    for (final OntologySettled<T> one : settled) {
      if (one instanceof Refused<T> refused) {
        return refused(refused.reason());
      }
      values.add(((Value<T>) one).value());
    }
    return of(List.copyOf(values));
  }

  default <R> OntologySettled<R> then(final Function<T, OntologySettled<R>> next) {
    return switch (this) {
      case Value<T> found -> next.apply(found.value());
      case Refused<T> refused -> refused(refused.reason());
    };
  }

  default <R> OntologySettled<R> map(final Function<T, R> change) {
    return then(value -> of(change.apply(value)));
  }
}
