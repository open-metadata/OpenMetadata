/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.secrets.converter;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.ReflectionException;

/**
 * Currently when an object is converted into a specific class using `JsonUtils.convertValue` there`Object` fields that
 * are not converted into any concrete class which could lead to assign a `LinkedMap` to the `Object` field.
 *
 * <p>This abstract class wrap these `JsonUtils.convertValue` adding transformation to those `Object` fields into
 * specific classes.
 */
public abstract class ClassConverter {

  protected final Class<?> clazz;

  protected ClassConverter(Class<?> clazz) {
    this.clazz = clazz;
  }

  public Object convert(Object object) {
    return JsonUtils.convertValue(object, this.clazz);
  }

  protected Object convert(Object object, Class<?> clazz) {
    try {
      return ClassConverterFactory.getConverter(clazz).convert(object);
    } catch (Exception ignore) {
      // this can be ignored
      return null;
    }
  }

  /**
   * Converts to the first candidate that accepts the value. When none does and a nested value was
   * refused by {@link UnmatchedOptions}, that refusal is the error, so it names what did not match.
   */
  protected Optional<Object> tryToConvertOrFail(Object object, List<Class<?>> candidateClasses) {
    if (object != null) {
      List<UnmatchedOptions.Refused> refusals = new ArrayList<>();
      Object converted =
          candidateClasses.stream()
              .map(candidateClazz -> convertNotingRefusal(object, candidateClazz, refusals))
              .filter(Objects::nonNull)
              .findFirst()
              .orElseThrow(() -> conversionFailure(object, refusals));
      return Optional.of(
          ClassConverterFactory.getConverter(converted.getClass()).convert(converted));
    }
    return Optional.empty();
  }

  private static Object convertNotingRefusal(
      Object object, Class<?> clazz, List<UnmatchedOptions.Refused> refusals) {
    try {
      return ClassConverterFactory.getConverter(clazz).convert(object);
    } catch (UnmatchedOptions.Refused refused) {
      refusals.add(refused);
      return null;
    } catch (Exception ignore) {
      return null;
    }
  }

  private static IllegalArgumentException conversionFailure(
      Object object, List<UnmatchedOptions.Refused> refusals) {
    return refusals.isEmpty()
        ? new IllegalArgumentException(
            String.format(
                "Cannot convert [%s] due to missing converter implementation.",
                object.getClass().getSimpleName()))
        : refusals.getFirst();
  }

  // method called when and Object field can expect a HashMap or a specific class
  /**
   * Reads {@code property} off {@code target}, converts it against {@code candidates} and writes it
   * back.
   *
   * <p>Mostly for {@code Object}-typed properties, i.e. the ones jsonschema2pojo emits for a JSON
   * Schema {@code oneOf}. Jackson leaves a {@code LinkedHashMap} in such a field, and neither the
   * password masker nor the secrets manager descends into a non-{@code org.openmetadata} value, so
   * every {@code format: password} leaf below it stays in the clear until it is typed again here.
   *
   * <p>A typed property works too: it is run through its own registered converter, which is how a
   * {@code oneOf} nested inside it (e.g. {@code GCPCredentials.gcpConfig}) gets typed.
   *
   * <p>An empty map is left as it is: choosing "None" for an optional {@code oneOf} submits {@code
   * {}}, and since Jackson does not enforce JSON Schema {@code required} it would convert to the
   * first candidate, filled with schema defaults. An empty map holds no secret to mask.
   */
  protected void convertProperty(Object target, String property, List<Class<?>> candidates) {
    String accessorSuffix = Character.toUpperCase(property.charAt(0)) + property.substring(1);
    try {
      Method getter = target.getClass().getMethod("get" + accessorSuffix);
      Object value = getter.invoke(target);
      Optional<Object> converted =
          isEmptyMap(value) ? Optional.empty() : tryToConvert(property, value, candidates);
      converted.ifPresent(
          typed -> {
            try {
              target
                  .getClass()
                  .getMethod("set" + accessorSuffix, getter.getReturnType())
                  .invoke(target, typed);
            } catch (ReflectiveOperationException e) {
              throw new ReflectionException(
                  String.format(
                      "Failed to set property [%s] on [%s]: %s",
                      property, target.getClass().getSimpleName(), e.getMessage()),
                  e);
            }
          });
    } catch (ReflectiveOperationException e) {
      throw new ReflectionException(
          String.format(
              "Failed to convert property [%s] on [%s]: %s",
              property, target.getClass().getSimpleName(), e.getMessage()),
          e);
    }
  }

  private static boolean isEmptyMap(Object value) {
    return value instanceof Map<?, ?> map && map.isEmpty();
  }

  protected Optional<Object> tryToConvert(Object object, List<Class<?>> candidateClasses) {
    return tryToConvert(null, object, candidateClasses);
  }

  /**
   * A value no candidate accepts is handed to {@link UnmatchedOptions}, which may refuse it and
   * names {@code property} when it does. An enum candidate stands for a string option and is never
   * a conversion target.
   */
  protected Optional<Object> tryToConvert(
      String property, Object object, List<Class<?>> candidateClasses) {
    if (object != null) {
      Optional<Object> converted =
          candidateClasses.stream()
              .filter(candidateClazz -> !candidateClazz.isEnum())
              .map(candidateClazz -> convert(object, candidateClazz))
              .filter(Objects::nonNull)
              .findFirst();
      if (converted.isPresent()) {
        return Optional.of(
            ClassConverterFactory.getConverter(converted.get().getClass())
                .convert(converted.get()));
      }
    }
    return object == null
        ? Optional.empty()
        : Optional.of(UnmatchedOptions.resolve(property, object, candidateClasses));
  }
}
