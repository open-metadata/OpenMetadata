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

package org.openmetadata.service.secrets.converter;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.openmetadata.annotations.PasswordField;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.ReflectionUtil;

/**
 * What a {@link ClassConverter} does with a non-empty map, list or scalar that matches none of the
 * options of its {@code oneOf} when at least one option can hold a secret. The secret entry points
 * pick a {@link Handler} for the length of one conversion: {@link #refuse()} when saving, {@link
 * #replaceLeaves(UnaryOperator)} when reading, and {@link #repairOrRefuse(Consumer)} when {@code
 * migrate} stores again what is already stored. Every other conversion keeps the value as it is.
 */
public final class UnmatchedOptions {

  private static final ThreadLocal<Handler> HANDLER = new ThreadLocal<>();
  private static final Map<Class<?>, Boolean> CAN_HOLD_SECRET = new ConcurrentHashMap<>();
  private static final String OPENMETADATA_PACKAGE = "org.openmetadata";

  private UnmatchedOptions() {}

  @FunctionalInterface
  public interface Handler {
    Object handle(Unmatched unmatched);
  }

  /** A value that matches none of {@code options}; {@code property} is null when it is not known. */
  public record Unmatched(String property, Object value, List<Class<?>> options) {

    /** Names the property, the options and the keys no option declares, never a value. */
    public String describe() {
      String subject = property == null ? "A value" : String.format("The value of [%s]", property);
      String optionNames =
          options.stream().map(Class::getSimpleName).collect(Collectors.joining(", "));
      String reason = value instanceof Map<?, ?> map ? mapReason(map) : "its type fits no option";
      return String.format(
          "%s matches none of its options [%s]: %s.", subject, optionNames, reason);
    }

    private String mapReason(Map<?, ?> map) {
      Set<String> undeclared = undeclaredKeys(map);
      return undeclared.isEmpty()
          ? "its keys and values fit no single option"
          : "no option declares " + undeclared;
    }

    Set<String> undeclaredKeys(Map<?, ?> map) {
      Set<String> keys =
          map.keySet().stream().map(String::valueOf).collect(Collectors.toCollection(TreeSet::new));
      options.forEach(option -> keys.removeAll(declaredKeys(option)));
      return keys;
    }
  }

  /** The refusal {@link #refuse()} throws. */
  public static final class Refused extends IllegalArgumentException {
    Refused(String message) {
      super(message);
    }
  }

  public static Handler refuse() {
    return unmatched -> {
      throw new Refused(unmatched.describe());
    };
  }

  /**
   * A repair of a value that matched none of its options: the names of the keys removed, which no
   * option declares, and the property they were removed from, or its options when the property is
   * not known. It holds no value.
   */
  public record Repair(String property, List<String> options, Set<String> removedKeys) {

    /** {@code [authType]}, or the options when the property is not known. */
    public String subject() {
      return property == null
          ? String.format("the value with options %s", options)
          : String.format("[%s]", property);
    }
  }

  /**
   * Repairs a stored map the way editing and saving the connection does: removes the keys no
   * option declares, which the schema does not allow, and converts the rest when it then matches
   * exactly one option. A declared key is never removed. Anything else is refused like {@link
   * #refuse()}. {@code onRepair} receives each repair.
   */
  public static Handler repairOrRefuse(Consumer<Repair> onRepair) {
    return unmatched ->
        repair(unmatched, onRepair).orElseThrow(() -> new Refused(unmatched.describe()));
  }

  private static Optional<Object> repair(Unmatched unmatched, Consumer<Repair> onRepair) {
    Optional<Object> repaired = Optional.empty();
    if (unmatched.value() instanceof Map<?, ?> map) {
      Set<String> undeclared = unmatched.undeclaredKeys(map);
      Map<Object, Object> rest = new LinkedHashMap<>(map);
      rest.keySet().removeIf(key -> undeclared.contains(String.valueOf(key)));
      List<Object> matches =
          undeclared.isEmpty() || rest.isEmpty() ? List.of() : matchingOptions(rest, unmatched);
      if (matches.size() == 1) {
        repaired = Optional.of(matches.getFirst());
        onRepair.accept(new Repair(unmatched.property(), optionNames(unmatched), undeclared));
      }
    }
    return repaired;
  }

  private static List<String> optionNames(Unmatched unmatched) {
    return unmatched.options().stream().map(Class::getSimpleName).toList();
  }

  private static List<Object> matchingOptions(Map<Object, Object> rest, Unmatched unmatched) {
    return unmatched.options().stream()
        .filter(option -> !option.isEnum())
        .map(option -> convertOrNull(rest, option))
        .filter(Objects::nonNull)
        .toList();
  }

  private static Object convertOrNull(Map<Object, Object> value, Class<?> option) {
    try {
      return ClassConverterFactory.getConverter(option).convert(value);
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** Returns a copy of the value with every scalar leaf, at any depth, replaced by {@code leaf}. */
  public static Handler replaceLeaves(UnaryOperator<Object> leaf) {
    return unmatched -> replaceLeaves(unmatched.value(), leaf);
  }

  public static <T> T during(Handler handler, Supplier<T> conversion) {
    Handler previous = HANDLER.get();
    HANDLER.set(handler);
    try {
      return conversion.get();
    } finally {
      restore(previous);
    }
  }

  public static void runDuring(Handler handler, Runnable conversion) {
    during(
        handler,
        () -> {
          conversion.run();
          return null;
        });
  }

  private static void restore(Handler previous) {
    if (previous == null) {
      HANDLER.remove();
    } else {
      HANDLER.set(previous);
    }
  }

  static Object resolve(String property, Object value, List<Class<?>> options) {
    Handler handler = HANDLER.get();
    return handler != null && isSecretBearing(value, options)
        ? handler.handle(new Unmatched(property, value, options))
        : value;
  }

  private static boolean isSecretBearing(Object value, List<Class<?>> options) {
    return hasUntypedContent(value)
        && !isValueOfAnEnumOption(value, options)
        && options.stream().anyMatch(UnmatchedOptions::canHoldSecret);
  }

  /**
   * A map, list or scalar as Jackson leaves it in an untyped field. An empty one holds nothing, and
   * a typed object is walked by the masker and the secrets manager like any other.
   */
  private static boolean hasUntypedContent(Object value) {
    return switch (value) {
      case Map<?, ?> map -> !map.isEmpty();
      case Collection<?> collection -> !collection.isEmpty();
      case CharSequence text -> !text.isEmpty();
      default -> value instanceof Number || value instanceof Boolean;
    };
  }

  /** An enum option matches one of its own values, which the converters keep as they are. */
  private static boolean isValueOfAnEnumOption(Object value, List<Class<?>> options) {
    return value instanceof String text
        && options.stream()
            .filter(Class::isEnum)
            .anyMatch(option -> enumValues(option).contains(text));
  }

  private static Set<String> enumValues(Class<?> option) {
    return Arrays.stream(option.getEnumConstants())
        .map(constant -> JsonUtils.valueToTree(constant).asText())
        .collect(Collectors.toSet());
  }

  private static Object replaceLeaves(Object value, UnaryOperator<Object> leaf) {
    return switch (value) {
      case null -> null;
      case Map<?, ?> map -> replaceMapLeaves(map, leaf);
      case Collection<?> collection -> replaceCollectionLeaves(collection, leaf);
      default -> leaf.apply(value);
    };
  }

  private static Map<Object, Object> replaceMapLeaves(Map<?, ?> map, UnaryOperator<Object> leaf) {
    Map<Object, Object> copy = new LinkedHashMap<>();
    map.forEach((key, entry) -> copy.put(key, replaceLeaves(entry, leaf)));
    return copy;
  }

  private static List<Object> replaceCollectionLeaves(
      Collection<?> collection, UnaryOperator<Object> leaf) {
    List<Object> copy = new ArrayList<>();
    collection.forEach(element -> copy.add(replaceLeaves(element, leaf)));
    return copy;
  }

  private static Set<String> declaredKeys(Class<?> option) {
    return Arrays.stream(option.getDeclaredFields())
        .map(field -> field.getAnnotation(JsonProperty.class))
        .filter(Objects::nonNull)
        .map(JsonProperty::value)
        .collect(Collectors.toSet());
  }

  private static boolean canHoldSecret(Class<?> option) {
    return CAN_HOLD_SECRET.computeIfAbsent(option, UnmatchedOptions::scanForSecret);
  }

  /** Walks the getters of {@code root} and of every generated type reachable from them. */
  private static boolean scanForSecret(Class<?> root) {
    Deque<Class<?>> pending = new ArrayDeque<>(List.of(root));
    Set<Class<?>> visited = new HashSet<>();
    boolean found = false;
    while (!found && !pending.isEmpty()) {
      Class<?> type = pending.poll();
      found = visited.add(type) && hasSecretGetter(type, pending);
    }
    return found;
  }

  /**
   * A password getter can hold a secret, and so can an untyped one, which holds another {@code
   * oneOf}. Generated types reached through the other getters are queued for the caller to scan.
   */
  private static boolean hasSecretGetter(Class<?> type, Deque<Class<?>> pending) {
    boolean found = false;
    for (Method getter : type.getMethods()) {
      if (ReflectionUtil.isGetMethodOfObject(getter)) {
        found |=
            getter.isAnnotationPresent(PasswordField.class)
                || getter.getReturnType() == Object.class;
        pending.addAll(generatedTypes(getter.getGenericReturnType()));
      }
    }
    return found;
  }

  private static List<Class<?>> generatedTypes(Type type) {
    List<Type> types =
        type instanceof ParameterizedType parameterized
            ? Arrays.asList(parameterized.getActualTypeArguments())
            : List.of(type);
    return types.stream()
        .filter(Class.class::isInstance)
        .<Class<?>>map(candidate -> (Class<?>) candidate)
        .filter(UnmatchedOptions::isGeneratedType)
        .toList();
  }

  private static boolean isGeneratedType(Class<?> type) {
    return !type.isEnum() && type.getPackageName().startsWith(OPENMETADATA_PACKAGE);
  }
}
