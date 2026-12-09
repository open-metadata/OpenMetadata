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
package org.openmetadata.mcp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.SearchAccessBoundaryRules;
import org.openmetadata.service.search.SearchAccessBoundaryRules.BytecodeViolations;

/**
 * Enforces a zero-escape Search AccessScope bytecode boundary across {@code openmetadata-mcp} using
 * the shared {@link SearchAccessBoundaryRules} published by {@code openmetadata-service}.
 */
class McpSearchAccessBoundaryTest {

  @Test
  void enforceZeroEscapeSearchBoundaryAcrossOpenMetadataMcp() throws IOException {
    Path classesDir = Path.of("target/classes");
    JavaClasses classes = SearchAccessBoundaryRules.importClasses(classesDir);

    Map<String, Integer> restrictedDecisionAccesses =
        SearchAccessBoundaryRules.countRestrictedSearchDecisionAccesses(classes);
    assertTrue(
        restrictedDecisionAccesses.isEmpty(),
        "MCP has no allowlisted Search decision accesses: " + restrictedDecisionAccesses);

    Map<String, Integer> rawDeps =
        SearchAccessBoundaryRules.countRawSearchClientDependencies(classes);
    assertTrue(
        rawDeps.isEmpty(), "openmetadata-mcp must not depend on raw ES/OS clients: " + rawDeps);

    Map<String, Integer> escapeCalls = SearchAccessBoundaryRules.countLowLevelEscapeCalls(classes);
    assertTrue(
        escapeCalls.isEmpty(),
        "openmetadata-mcp must not call low-level search client escape hatches: " + escapeCalls);

    BytecodeViolations bytecode = SearchAccessBoundaryRules.scanBytecode(classesDir);
    assertTrue(
        bytecode.nullScopeCallsByClass().isEmpty(),
        "openmetadata-mcp must not pass null SubjectContext/AccessScope to search reads: "
            + bytecode.nullScopeCallsByClass());
    assertTrue(
        bytecode.methodReferenceBypassesByClass().isEmpty(),
        "openmetadata-mcp must not use unscoped search method references: "
            + bytecode.methodReferenceBypassesByClass());

    Map<String, List<String>> legacyReads =
        SearchAccessBoundaryRules.findLegacySubjectlessReads(classes);
    assertTrue(
        legacyReads.isEmpty(),
        "openmetadata-mcp must not invoke legacy subjectless search reads: " + legacyReads);

    Map<String, Integer> systemCalls = SearchAccessBoundaryRules.countSystemScopeCalls(classes);
    assertTrue(
        systemCalls.isEmpty(),
        "openmetadata-mcp must not create unchecked AccessScope.system(...) reads: " + systemCalls);
  }
}
