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

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.datacontract.odcs.ODCSRuleOutcome.TestCaseOutcome;
import org.openmetadata.service.datacontract.odcs.ODCSRuleOutcome.UnsupportedOutcome;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityLockedException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.resources.dqtests.TestCaseMapper;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Creates, or updates, the test cases {@link ODCSQualityRuleMapper} described. A test case with the
 * same name may already exist on the table. When the contract already owns it, or an earlier ODCS
 * import created it, it is updated in place. When it belongs to someone else it is not written: it
 * is linked if it already runs the same test with the same parameters and dynamic assertion, and
 * the rule is skipped otherwise. Once linked it is the contract's own, so later imports keep it in step with the rule.
 */
@Slf4j
public final class ODCSTestCaseMaterializer {
  private static final String TEST_DEFINITION_FIELD = "testDefinition";

  /** Authorizes writing one test case before it is persisted; throws when the caller may not. */
  @FunctionalInterface
  public interface WriteGuard {
    void authorize(TestCase testCase, boolean overwritesExisting);

    default void authorize(TestCase testCase, TestCase existing) {
      authorize(testCase, existing != null);
    }
  }

  /**
   * @param ownedTestCaseIds test cases the contract already links, which the import may update
   */
  public record Request(
      List<TestCaseOutcome> outcomes, Set<UUID> ownedTestCaseIds, WriteGuard guard, String user) {}

  /** Test cases to link to the contract, and the rules whose test case could not be written. */
  public record Result(List<EntityReference> testCases, List<UnsupportedOutcome> skipped) {}

  private final TestCaseRepository repository;
  private final TestCaseMapper mapper = new TestCaseMapper();

  public ODCSTestCaseMaterializer(TestCaseRepository repository) {
    this.repository = repository;
  }

  /**
   * Writes the test cases only once the caller is authorized for all of them, so an import the
   * caller may not complete leaves nothing behind. A test case OpenMetadata rejects is skipped with
   * the reason; the others are still written.
   */
  public Result materialize(Request request) {
    List<Step> planned = planAndAuthorize(request);
    List<Step> settled =
        planned.stream()
            .map(step -> step instanceof Write write ? persist(write, request) : step)
            .toList();
    return new Result(
        settled.stream()
            .map(ODCSTestCaseMaterializer::linkedTestCase)
            .filter(Objects::nonNull)
            .toList(),
        settled.stream()
            .filter(Skip.class::isInstance)
            .map(step -> ((Skip) step).outcome())
            .toList());
  }

  /**
   * What {@link #materialize} would skip because a different test case already has the name,
   * without writing anything. Each test case it would write goes through the request's guard, so a
   * preview can tell which writes the import would need permission for.
   */
  public List<UnsupportedOutcome> preview(Request request) {
    return planAndAuthorize(request).stream()
        .filter(Skip.class::isInstance)
        .map(step -> ((Skip) step).outcome())
        .toList();
  }

  private List<Step> planAndAuthorize(Request request) {
    List<Step> planned =
        request.outcomes().stream().map(outcome -> plan(outcome, request)).toList();
    planned.stream()
        .filter(Write.class::isInstance)
        .map(Write.class::cast)
        .forEach(write -> request.guard().authorize(write.testCase(), write.existing()));
    return planned;
  }

  /** What becomes of one rule's test case, decided before anything is written. */
  private sealed interface Step permits Write, Linked, Skip {}

  private record Write(TestCaseOutcome outcome, TestCase testCase, TestCase existing)
      implements Step {}

  private record Linked(EntityReference testCase) implements Step {}

  private record Skip(UnsupportedOutcome outcome, EntityReference retainedLink) implements Step {
    private Skip(UnsupportedOutcome outcome) {
      this(outcome, null);
    }
  }

  private static EntityReference linkedTestCase(Step step) {
    return switch (step) {
      case Linked linked -> linked.testCase();
      case Skip skipped -> skipped.retainedLink();
      case Write write -> throw new IllegalStateException("Test case write is still pending");
    };
  }

  private Step plan(TestCaseOutcome outcome, Request request) {
    TestCase testCase = mapper.createToEntity(outcome.testCase(), request.user());
    repository.setFullyQualifiedName(testCase);
    TestCase existing = findExisting(testCase.getFullyQualifiedName());
    return isOwnedBySomeoneElse(existing, request)
        ? linkIfSameTest(existing, testCase)
            .<Step>map(Linked::new)
            .orElseGet(() -> new Skip(nameTakenOutcome(outcome)))
        : write(outcome, testCase, existing);
  }

  /** Re-importing a rule rewrites its test, not the review status the test case has reached. */
  private static Write write(TestCaseOutcome outcome, TestCase testCase, TestCase existing) {
    if (existing != null) {
      testCase.setEntityStatus(existing.getEntityStatus());
    }
    return new Write(outcome, testCase, existing);
  }

  private Step persist(Write write, Request request) {
    Step settled;
    try {
      settled = new Linked(save(write, request.user()).getEntityReference());
    } catch (PreconditionFailedException | EntityLockedException e) {
      LOG.debug(
          "Test case for ODCS rule '{}' changed or is locked", write.outcome().rule().getName(), e);
      settled =
          new Skip(
              new UnsupportedOutcome(write.outcome().rule(), rejectedReason(e)),
              retainedLink(write.existing(), request.ownedTestCaseIds()));
    } catch (IllegalArgumentException | BadRequestException | EntityNotFoundException e) {
      LOG.debug("Test case for ODCS rule '{}' was rejected", write.outcome().rule().getName(), e);
      settled = new Skip(new UnsupportedOutcome(write.outcome().rule(), rejectedReason(e)));
    } catch (UnableToExecuteStatementException e) {
      if (write.existing() != null || !EntityRepository.isDuplicateKeyException(e)) {
        throw e;
      }
      LOG.debug("Test case for ODCS rule '{}' conflicts", write.outcome().rule().getName(), e);
      settled =
          new Skip(
              new UnsupportedOutcome(
                  write.outcome().rule(),
                  "A test case with this name was created during import. Retry the import."));
    }
    return settled;
  }

  private EntityReference retainedLink(TestCase existing, Set<UUID> ownedTestIds) {
    EntityReference retained = null;
    if (existing != null && ownedTestIds.contains(existing.getId())) {
      retained =
          repository
              .getByNameOrNull(
                  null,
                  existing.getFullyQualifiedName(),
                  Fields.EMPTY_FIELDS,
                  Include.NON_DELETED,
                  false)
              .filter(current -> existing.getId().equals(current.getId()))
              .map(TestCase::getEntityReference)
              .orElse(null);
    }
    return retained;
  }

  private TestCase save(Write write, String user) {
    TestCase saved;
    if (write.existing() != null) {
      EntityRepository.checkModificationAllowedByLock(write.existing());
      repository.prepareInternal(write.testCase(), write.existing());
      saved =
          repository.updateIfCurrent(null, write.existing(), write.testCase(), user).getEntity();
    } else {
      saved =
          repository.create(null, write.testCase(), user, ImpersonationContext.getImpersonatedBy());
    }
    return saved;
  }

  private TestCase findExisting(String fullyQualifiedName) {
    return repository
        .getByNameOrNull(
            null,
            fullyQualifiedName,
            repository.getFields(TEST_DEFINITION_FIELD),
            Include.ALL,
            false)
        .orElse(null);
  }

  private static boolean isOwnedBySomeoneElse(TestCase existing, Request request) {
    return existing != null
        && !Boolean.TRUE.equals(existing.getDeleted())
        && !request.ownedTestCaseIds().contains(existing.getId())
        && !existing.getName().startsWith(ODCSTestCaseNames.GENERATED_PREFIX);
  }

  private static Optional<EntityReference> linkIfSameTest(TestCase existing, TestCase wanted) {
    String existingDefinition = existing.getTestDefinition().getFullyQualifiedName();
    String wantedDefinition = wanted.getTestDefinition().getFullyQualifiedName();
    boolean sameTest =
        existingDefinition.equalsIgnoreCase(wantedDefinition)
            && parameters(existing).equals(parameters(wanted))
            && isDynamic(existing) == isDynamic(wanted);
    return sameTest ? Optional.of(existing.getEntityReference()) : Optional.empty();
  }

  private static boolean isDynamic(TestCase testCase) {
    return Boolean.TRUE.equals(testCase.getUseDynamicAssertion());
  }

  private static Map<String, String> parameters(TestCase testCase) {
    return listOrEmpty(testCase.getParameterValues()).stream()
        .filter(parameter -> parameter.getName() != null && parameter.getValue() != null)
        .collect(
            Collectors.toMap(
                TestCaseParameterValue::getName,
                TestCaseParameterValue::getValue,
                (first, second) -> second));
  }

  private static UnsupportedOutcome nameTakenOutcome(TestCaseOutcome outcome) {
    return new UnsupportedOutcome(
        outcome.rule(),
        String.format(
            "A test case named '%s' with a different test, parameters or dynamic assertion"
                + " already exists there and was left unchanged.",
            outcome.testCase().getName()));
  }

  private static String rejectedReason(RuntimeException e) {
    return "OpenMetadata rejected the test case: " + e.getMessage();
  }
}
