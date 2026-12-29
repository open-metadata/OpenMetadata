package org.openmetadata.service.rules;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.jamsesso.jsonlogic.JsonLogic;
import io.github.jamsesso.jsonlogic.JsonLogicException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.settings.SettingsCache;

@Slf4j
public class RuleEngine {

  @Getter private static final RuleEngine instance = new RuleEngine();
  private final ThreadLocal<JsonLogic> jsonLogicThreadLocal;

  private RuleEngine() {
    this.jsonLogicThreadLocal =
        ThreadLocal.withInitial(
            () -> {
              JsonLogic jsonLogic = new JsonLogic();
              LogicOps.addCustomOps(jsonLogic);
              return jsonLogic;
            });
  }

  public Object apply(String rule, Map<String, Object> context) {
    try {
      return jsonLogicThreadLocal.get().apply(normalizeRule(rule), context);
    } catch (Exception e) {
      // Return false, falls back to triggering workflow
      return false;
    }
  }

  /**
   * Evaluates the default platform entity semantics rules against the provided entity
   */
  public void evaluate(EntityInterface<?> facts) {
    evaluate(facts, null, true, false);
  }

  /**
   * Whether an entity's rules can only be judged once it inherits: it has data products but no
   * domain of its own, so the domain the data products are checked against may come from its
   * parent. A create or PUT builds the entity before the parent is attached, so these are checked
   * by the repository after it is ({@code EntityRepository#evaluateRulesDeferredUntilInherited}).
   */
  public static boolean dependsOnInheritedDomains(EntityInterface<?> entity) {
    return !nullOrEmpty(entity.getDataProducts())
        && listOrEmpty(entity.getDomains()).stream()
            .allMatch(domain -> Boolean.TRUE.equals(domain.getInherited()));
  }

  public void evaluate(EntityInterface<?> facts, boolean enforcePlatform, boolean enforceContract) {
    evaluate(facts, null, enforcePlatform, enforceContract);
  }

  public void evaluateUpdate(EntityInterface<?> original, EntityInterface<?> updated) {
    List<SemanticsRule> originalErrors = evaluateAndReturn(original, null, true, false);
    List<SemanticsRule> updatedErrors = evaluateAndReturn(updated, null, true, false);

    // If the updated entity is not fixing anything, throw a validation exception
    if (!nullOrEmpty(updatedErrors) && updatedErrors.size() >= originalErrors.size()) {
      raiseErroredRules(updatedErrors);
    }
  }

  public void evaluate(
      EntityInterface<?> facts,
      List<SemanticsRule> rules,
      boolean enforcePlatform,
      boolean enforceContract) {
    List<SemanticsRule> erroredRules =
        evaluateAndReturn(facts, rules, enforcePlatform, enforceContract);
    raiseErroredRules(erroredRules);
  }

  private void raiseErroredRules(List<SemanticsRule> erroredRules) {
    if (!nullOrEmpty(erroredRules) && erroredRules.size() == 1) {
      throw new RuleValidationException(
          erroredRules.getFirst(), "Entity does not satisfy the rule");
    }
    if (!nullOrEmpty(erroredRules)) {
      throw new RuleValidationException(erroredRules, "Entity does not satisfy multiple rules");
    }
  }

  public List<SemanticsRule> evaluateAndReturn(
      EntityInterface<?> facts,
      List<SemanticsRule> rules,
      boolean enforcePlatform,
      boolean enforceContract) {
    List<SemanticsRule> rulesToEvaluate =
        getRulesToEvaluate(facts, rules, enforcePlatform, enforceContract);
    List<SemanticsRule> erroredRules = new ArrayList<>();
    rulesToEvaluate.forEach(
        rule -> {
          if (shouldApplyRule(facts, rule)) {
            try {
              validateRule(facts, rule);
            } catch (RuleValidationException e) {
              erroredRules.add(rule);
            }
          }
        });

    return erroredRules;
  }

  private List<SemanticsRule> getRulesToEvaluate(
      EntityInterface<?> facts,
      List<SemanticsRule> rules,
      boolean enforcePlatform,
      boolean enforceContract) {
    ArrayList<SemanticsRule> rulesToEvaluate = new ArrayList<>();
    if (enforcePlatform) {
      rulesToEvaluate.addAll(getEnabledEntitySemantics());
    }
    if (enforceContract) {
      DataContract entityContract = getEntityDataContractSafely(facts);
      if (entityContract != null
          && entityContract.getEntityStatus() == EntityStatus.APPROVED
          && !nullOrEmpty(entityContract.getSemantics())) {
        rulesToEvaluate.addAll(entityContract.getSemantics());
      }
    }
    if (!nullOrEmpty(rules)) {
      rulesToEvaluate.addAll(rules);
    }

    if (nullOrEmpty(rulesToEvaluate)) {
      return List.of(); // No rules to evaluate
    }
    return rulesToEvaluate;
  }

  public Boolean shouldApplyRule(EntityInterface<?> facts, SemanticsRule rule) {
    if (!rule.getEnabled()) {
      return false; // If the rule is not enabled, skip it
    }
    // If the rule is not entity-specific, apply it
    if (rule.getEntityType() == null && nullOrEmpty(rule.getIgnoredEntities())) {
      return true;
    }
    // Then, apply the rule only if type matches
    if (rule.getEntityType() != null) {
      return Entity.getEntityRepository(rule.getEntityType()).getEntityClass().isInstance(facts);
    }
    // Finally, check if the rule is not ignored for the entity type
    if (!nullOrEmpty(rule.getIgnoredEntities())) {
      List<? extends Class<? extends EntityInterface<?>>> ignoredEntities =
          rule.getIgnoredEntities().stream()
              .map(Entity::getEntityRepository)
              .map(EntityRepository::getEntityClass)
              .toList();
      return !ignoredEntities.contains(facts.getClass());
    }
    return true; // Default case, apply the rule
  }

  public boolean isRuleEnabled(String ruleName) {
    return getEnabledEntitySemantics().stream().anyMatch(rule -> ruleName.equals(rule.getName()));
  }

  /**
   * Whether any enabled platform rule is built on the given JSON Logic operation (e.g. {@code
   * validateDataProductDomainMatch}). Matches on the rule's logic rather than its name, which admins
   * can edit.
   */
  public boolean isOperationEnabled(String operation) {
    return getEnabledEntitySemantics().stream()
        .anyMatch(rule -> JsonUtils.readTree(rule.getRule()).has(operation));
  }

  private List<SemanticsRule> getEnabledEntitySemantics() {
    try {
      if (Entity.getSystemRepository() == null) {
        return List.of();
      }
      EntityRulesSettings settings =
          SettingsCache.getSetting(SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class);
      if (settings == null || nullOrEmpty(settings.getEntitySemantics())) {
        return List.of();
      }
      return settings.getEntitySemantics().stream().filter(SemanticsRule::getEnabled).toList();
    } catch (EntityNotFoundException e) {
      LOG.debug(
          "Entity rules settings unavailable, skipping platform semantics: {}", e.getMessage());
      return List.of();
    }
  }

  private void validateRule(Object facts, SemanticsRule rule) throws RuleValidationException {
    try {
      JsonLogic jsonLogic = jsonLogicThreadLocal.get();
      Object rawResult = jsonLogic.apply(normalizeRule(rule.getRule()), JsonUtils.getMap(facts));
      if (!(rawResult instanceof Boolean result) || !result) {
        throw new RuleValidationException(rule, "Entity does not satisfy the rule");
      }
    } catch (JsonLogicException | JsonProcessingException e) {
      throw new RuleValidationException(rule, e.getMessage(), e);
    }
  }

  private DataContract getEntityDataContractSafely(EntityInterface<?> entity) {
    try {
      return ((DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT))
          .getEffectiveDataContract(entity);
    } catch (Exception e) {
      LOG.debug("Failed to load data contracts for entity {}: {}", entity.getId(), e.getMessage());
      return null;
    }
  }

  private static String normalizeRule(String filterLogic) throws JsonProcessingException {
    return JsonUtils.getObjectMapper().writeValueAsString(parseRule(filterLogic));
  }

  /** The rule as the engine evaluates it: unwrapped from a JSON string, legacy vars rewritten. */
  static Object parseRule(String filterLogic) throws JsonProcessingException {
    Object ruleObj = JsonUtils.getObjectMapper().readValue(filterLogic, Object.class);
    if (ruleObj instanceof String) {
      ruleObj = JsonUtils.getObjectMapper().readValue((String) ruleObj, Object.class);
    }
    return rewriteLegacyTierVar(ruleObj);
  }

  // Before #36609 the UI Tier field saved rules against {"var":"tier"}, but a serialized entity
  // carries its tier only as a Tier.* entry in `tags`. Rewriting at evaluation time fixes every
  // already-stored rule (workflows, triggers, data asset rules) without a migration or redeploy.
  private static Object rewriteLegacyTierVar(Object node) {
    if (node instanceof List<?> list) {
      return list.stream().map(RuleEngine::rewriteLegacyTierVar).toList();
    }
    if (node instanceof Map<?, ?> map) {
      if (map.size() == 1 && "tier".equals(map.get("var"))) {
        return Map.of("var", "tags");
      }
      Map<Object, Object> rewritten = new LinkedHashMap<>();
      map.forEach((key, value) -> rewritten.put(key, rewriteLegacyTierVar(value)));
      return rewritten;
    }
    return node;
  }
}
