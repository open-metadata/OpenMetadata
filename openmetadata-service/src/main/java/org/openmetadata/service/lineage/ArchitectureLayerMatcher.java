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

package org.openmetadata.service.lineage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.openmetadata.schema.api.lineage.ArchitectureLayer;

/**
 * Matches an asset to its architecture layer: the first layer, in layer order, with an FQN glob
 * that matches the asset's whole FQN, ignoring case, or a tag the asset carries, ignoring case. The
 * UI matcher ({@code architectureLayer.utils.ts}) follows the same rules, and both read the shared
 * cases in {@code lineage/architecture-layer-matcher-cases.json}. See
 * ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag.
 */
final class ArchitectureLayerMatcher {
  /** A matched layer and its position in the layer order, 0 for the first. */
  record Match(ArchitectureLayer layer, int index) {}

  private record CompiledLayer(
      ArchitectureLayer layer, int index, List<Pattern> patterns, Set<String> tags) {}

  private final List<CompiledLayer> layers;

  private ArchitectureLayerMatcher(List<CompiledLayer> layers) {
    this.layers = layers;
  }

  static ArchitectureLayerMatcher of(List<ArchitectureLayer> layers) {
    List<CompiledLayer> compiled = new ArrayList<>();
    List<ArchitectureLayer> ordered = layers == null ? List.of() : layers;
    for (int index = 0; index < ordered.size(); index++) {
      ArchitectureLayer layer = ordered.get(index);
      List<Pattern> patterns = new ArrayList<>();
      for (String glob : nullToEmpty(layer.getFqnPatterns())) {
        patterns.add(fqnGlobToPattern(glob));
      }
      Set<String> tags = new HashSet<>();
      for (String tag : nullToEmpty(layer.getTags())) {
        tags.add(tag.toLowerCase(Locale.ROOT));
      }
      compiled.add(new CompiledLayer(layer, index, patterns, tags));
    }
    return new ArchitectureLayerMatcher(List.copyOf(compiled));
  }

  boolean isEmpty() {
    return layers.isEmpty();
  }

  Optional<Match> match(String fqn, Collection<String> tagFqns) {
    Set<String> assetTags = new HashSet<>();
    for (String tag : tagFqns == null ? List.<String>of() : tagFqns) {
      if (tag != null) {
        assetTags.add(tag.toLowerCase(Locale.ROOT));
      }
    }
    for (CompiledLayer layer : layers) {
      if (matchesFqn(layer, fqn) || layer.tags().stream().anyMatch(assetTags::contains)) {
        return Optional.of(new Match(layer.layer(), layer.index()));
      }
    }
    return Optional.empty();
  }

  /**
   * Turns an FQN glob into a pattern that matches the whole FQN, ignoring case: {@code *} matches
   * any run of characters, dots included, and {@code ?} matches one character. Every other
   * character is literal.
   */
  static Pattern fqnGlobToPattern(String glob) {
    StringBuilder regex = new StringBuilder();
    StringBuilder literal = new StringBuilder();
    for (char c : glob.toCharArray()) {
      if (c == '*' || c == '?') {
        appendLiteral(regex, literal);
        regex.append(c == '*' ? ".*" : ".");
      } else {
        literal.append(c);
      }
    }
    appendLiteral(regex, literal);
    return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  }

  private static void appendLiteral(StringBuilder regex, StringBuilder literal) {
    if (!literal.isEmpty()) {
      regex.append(Pattern.quote(literal.toString()));
      literal.setLength(0);
    }
  }

  private static boolean matchesFqn(CompiledLayer layer, String fqn) {
    return fqn != null && layer.patterns().stream().anyMatch(p -> p.matcher(fqn).matches());
  }

  private static <T> List<T> nullToEmpty(List<T> list) {
    return list == null ? List.of() : list;
  }
}
