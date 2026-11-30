package org.openmetadata.service.jdbi3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.utils.JsonUtils;

/** Conservative transition of the two released NonSensitive content defaults. */
final class TagPersonalDateUpgrade {
  static final String DATE = "DateRecognizer";
  static final String PERSONAL_DATE = "PersonalDateRecognizer";
  static final String SPACY = "SpacyRecognizer";
  static final Set<String> AFFECTED_NAMES = Set.of(DATE, PERSONAL_DATE, SPACY);
  private static final List<String> RUNTIME_FIELDS =
      List.of("id", "version", "updatedAt", "updatedBy", "exceptionList");
  private static final ArrayNode PAIR_B = loadPair("B");
  private static final ArrayNode PAIR_C = loadPair("C");

  private TagPersonalDateUpgrade() {}

  record Result(ObjectNode tag, String reason) {
    boolean changed() {
      return "converted".equals(reason);
    }
  }

  static Result apply(ObjectNode stored) {
    final ObjectNode updated = stored.deepCopy();
    final List<ObjectNode> dates = namedEntries(stored, DATE);
    final List<ObjectNode> spacy = namedEntries(stored, SPACY);
    final List<ObjectNode> personal = namedEntries(stored, PERSONAL_DATE);
    final String reason = eligibilityReason(dates, spacy, personal);
    if ("converted".equals(reason)) {
      convertPair(updated);
    }
    return new Result(updated, reason);
  }

  private static String eligibilityReason(
      List<ObjectNode> dates, List<ObjectNode> spacy, List<ObjectNode> personal) {
    String reason;
    if (!personal.isEmpty()) {
      reason = dates.isEmpty() ? "already_current" : "mixed_version_default_collision";
    } else if (dates.size() != 1 || spacy.size() != 1) {
      reason = dates.size() > 1 || spacy.size() > 1 ? "collision" : "missing_pair";
    } else {
      reason = pairPolicyReason(dates.getFirst(), spacy.getFirst());
    }
    return reason;
  }

  private static String pairPolicyReason(ObjectNode date, ObjectNode spacy) {
    String reason = "modified";
    if (!date.path("isSystemDefault").asBoolean(false)
        || !spacy.path("isSystemDefault").asBoolean(false)) {
      reason = "ownership";
    } else if (matchesPair(date, spacy, PAIR_B) || matchesPair(date, spacy, PAIR_C)) {
      reason = "converted";
    }
    return reason;
  }

  private static boolean matchesPair(ObjectNode date, ObjectNode spacy, ArrayNode pair) {
    return fingerprint(date).equals(fingerprint((ObjectNode) pair.get(0)))
        && fingerprint(spacy).equals(fingerprint((ObjectNode) pair.get(1)));
  }

  private static ObjectNode fingerprint(ObjectNode recognizer) {
    final ObjectNode policy = recognizer.deepCopy();
    policy.remove(RUNTIME_FIELDS);
    putDefault(policy, "enabled", JsonUtils.readTree("true"));
    putDefault(policy, "target", JsonUtils.readTree("\"content\""));
    putDefault(policy, "confidenceThreshold", JsonUtils.readTree("0.6"));
    if (policy.path("recognizerConfig") instanceof ObjectNode config) {
      putDefault(config, "supportedLanguage", JsonUtils.readTree("\"en\""));
      putDefault(config, "context", JsonUtils.readTree("[]"));
    }
    return policy;
  }

  private static void putDefault(ObjectNode node, String name, JsonNode value) {
    if (!node.has(name)) {
      node.set(name, value);
    }
  }

  private static void convertPair(ObjectNode updated) {
    final ObjectNode date = namedEntries(updated, DATE).getFirst();
    date.put("name", PERSONAL_DATE);
    date.put("displayName", "Personal Date Recognizer");
    date.put("description", "Recognize actual dates with personal-date context.");
    ((ObjectNode) date.path("recognizerConfig")).put("name", PERSONAL_DATE);
    final ObjectNode config =
        (ObjectNode) namedEntries(updated, SPACY).getFirst().path("recognizerConfig");
    // Template equality proves the order and membership, including DATE_TIME in the first slot.
    ((ArrayNode) config.path("supportedEntities")).remove(0);
  }

  private static List<ObjectNode> namedEntries(ObjectNode tag, String name) {
    final List<ObjectNode> entries = new ArrayList<>();
    if (tag.path("recognizers").isArray()) {
      for (JsonNode entry : tag.path("recognizers")) {
        if (entry instanceof ObjectNode object && name.equals(object.path("name").asText())) {
          entries.add(object);
        }
      }
    }
    return entries;
  }

  static ArrayNode historicalPair(String variant) {
    return ("B".equals(variant) ? PAIR_B : PAIR_C).deepCopy();
  }

  private static ArrayNode loadPair(String variant) {
    final String path = "/json/recognizer-upgrades/non-sensitive-date-" + variant + ".json";
    final ArrayNode pair;
    try (InputStream stream = TagPersonalDateUpgrade.class.getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("Missing released recognizer template " + path);
      }
      pair =
          (ArrayNode) JsonUtils.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read released recognizer template " + path, e);
    }
    return pair;
  }
}
