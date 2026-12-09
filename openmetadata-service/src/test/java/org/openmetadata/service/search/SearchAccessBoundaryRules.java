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
package org.openmetadata.service.search;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Reusable bytecode boundary rules (ArchUnit + ASM) enforcing {@link SearchClient}'s {@link
 * AccessScope} read boundary across {@code openmetadata-service}, {@code openmetadata-mcp}, and
 * downstream distributions via {@code openmetadata-service}'s test-jar.
 */
public final class SearchAccessBoundaryRules {

  private static final String ES_ENGINE_PKG = "org.openmetadata.service.search.elasticsearch";
  private static final String OS_ENGINE_PKG = "org.openmetadata.service.search.opensearch";
  private static final String VECTOR_PKG = "org.openmetadata.service.search.vector";
  private static final String ES_RAW_CLIENT_PREFIX = "es.co.elastic.clients.";
  private static final String OS_RAW_CLIENT_PREFIX = "os.org.opensearch.client.";

  private static final Set<String> ESCAPE_METHODS =
      Set.of("getHighLevelClient", "getLowLevelClient", "rawSearchRequest");

  private static final Set<String> READ_METHODS =
      Set.of(
          "search",
          "searchForExport",
          "previewSearch",
          "searchBySourceUrl",
          "searchByField",
          "searchByFieldWithOptions",
          "searchByTerms",
          "listWithOffset",
          "listWithDeepPagination",
          "aggregate",
          "genericAggregation",
          "getEntityTypeCounts",
          "buildDIChart",
          "searchWithNLQ",
          "searchWithDirectQuery",
          "searchDataQualityLineage");

  private static final Set<String> SEARCH_OWNER_INTERNAL_NAMES =
      Set.of(
          Type.getInternalName(SearchClient.class),
          Type.getInternalName(SearchManagementClient.class),
          Type.getInternalName(DataInsightAggregatorClient.class),
          Type.getInternalName(SearchRepository.class),
          Type.getInternalName(SearchGateway.class),
          Type.getInternalName(AccessScope.class));

  private static final Set<String> ENGINE_CLASSES =
      Set.of(
          "org.openmetadata.service.search.elasticsearch.ElasticSearchEngine",
          "org.openmetadata.service.search.opensearch.OpenSearchEngine");

  private static final Set<String> CLIENT_CLASSES =
      Set.of(
          "org.openmetadata.service.search.elasticsearch.ElasticSearchClient",
          "org.openmetadata.service.search.opensearch.OpenSearchClient");

  private static final String SUBJECT_CONTEXT_DESC = Type.getDescriptor(SubjectContext.class);
  private static final String ACCESS_SCOPE_DESC = Type.getDescriptor(AccessScope.class);
  private static final String ACCESS_SCOPE_INTERNAL = Type.getInternalName(AccessScope.class);
  private static final String GATEWAY_INTERNAL = Type.getInternalName(SearchGateway.class);

  public record BytecodeViolations(
      Map<String, List<String>> nullScopeCallsByClass,
      Map<String, List<String>> methodReferenceBypassesByClass) {}

  private SearchAccessBoundaryRules() {}

  /** Imports compiled production bytecode from {@code classesDir}. */
  public static JavaClasses importClasses(Path classesDir) {
    return new ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPath(classesDir);
  }

  /** Counts restricted Search decision accesses per originating method and target member. */
  public static Map<String, Integer> countRestrictedSearchDecisionAccesses(JavaClasses classes) {
    Map<String, Integer> counts = new TreeMap<>();
    for (JavaClass javaClass : classes) {
      for (JavaAccess<?> access : javaClass.getAccessesFromSelf()) {
        if (access.getTargetOwner().isEquivalentTo(SearchAccessDecision.class)
            && isRestrictedSearchDecisionAccess(access)) {
          counts.merge(
              access.getOrigin().getFullName() + " -> " + access.getName(), 1, Integer::sum);
        }
      }
    }
    return counts;
  }

  private static boolean isRestrictedSearchDecisionAccess(JavaAccess<?> access) {
    boolean readsOffDecision =
        access instanceof JavaFieldAccess field
            && field.getAccessType() == JavaFieldAccess.AccessType.GET
            && field.getName().equals("NOT_ENFORCED");
    boolean usesEnumLookup =
        (access instanceof JavaMethodCall || access instanceof JavaMethodReference)
            && (access.getName().equals("valueOf") || access.getName().equals("values"));
    return readsOffDecision || usesEnumLookup;
  }

  /**
   * Counts direct bytecode dependencies on raw ES/OS client packages per top-level class outside
   * search engine packages.
   */
  public static Map<String, Integer> countRawSearchClientDependencies(JavaClasses classes) {
    Map<String, Integer> counts = new TreeMap<>();
    for (JavaClass javaClass : classes) {
      if (!isEngineImportExempt(javaClass)) {
        String owner = topLevelClassName(javaClass);
        for (Dependency dep : javaClass.getDirectDependenciesFromSelf()) {
          String target = dep.getTargetClass().getName();
          if (target.startsWith(ES_RAW_CLIENT_PREFIX) || target.startsWith(OS_RAW_CLIENT_PREFIX)) {
            counts.merge(owner, 1, Integer::sum);
          }
        }
      }
    }
    return counts;
  }

  /**
   * Counts calls to low-level search client escape hatches ({@code getHighLevelClient}, {@code
   * getLowLevelClient}, {@code rawSearchRequest}) per top-level class outside engine packages.
   */
  public static Map<String, Integer> countLowLevelEscapeCalls(JavaClasses classes) {
    Map<String, Integer> counts = new TreeMap<>();
    for (JavaClass javaClass : classes) {
      if (!isEnginePackage(javaClass)) {
        String owner = topLevelClassName(javaClass);
        for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
          if (ESCAPE_METHODS.contains(call.getName()) && isSearchEscapeOwner(call)) {
            counts.merge(owner, 1, Integer::sum);
          }
        }
      }
    }
    return counts;
  }

  /** Counts system-scope factories and direct constructor calls per top-level class. */
  public static Map<String, Integer> countSystemScopeCalls(JavaClasses classes) {
    Map<String, Integer> counts = new TreeMap<>();
    for (JavaClass javaClass : classes) {
      String owner = topLevelClassName(javaClass);
      for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
        if ("system".equals(call.getName())
            && call.getTargetOwner().isEquivalentTo(AccessScope.class)) {
          counts.merge(owner, 1, Integer::sum);
        }
      }
      for (var call : javaClass.getConstructorCallsFromSelf()) {
        if (call.getTargetOwner().isEquivalentTo(AccessScope.System.class)
            && !(javaClass.isEquivalentTo(AccessScope.class)
                && call.getOrigin().getName().equals("system"))) {
          counts.merge(owner, 1, Integer::sum);
        }
      }
    }
    return counts;
  }

  /**
   * Finds calls to {@link SearchEngine#execute} from classes other than {@link SearchGateway}, the
   * only place that builds the policy the engine enforces.
   */
  public static List<String> findEngineExecutionsOutsideGateway(JavaClasses classes) {
    List<String> violations = new ArrayList<>();
    for (JavaClass javaClass : classes) {
      if (!javaClass.isEquivalentTo(SearchGateway.class)) {
        for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
          if ("execute".equals(call.getName())
              && call.getTargetOwner().isEquivalentTo(SearchEngine.class)) {
            violations.add(javaClass.getName() + "." + call.getOrigin().getName());
          }
        }
      }
    }
    violations.sort(String::compareTo);
    return violations;
  }

  /**
   * Finds constructions of the Elasticsearch or OpenSearch {@code SearchEngine} outside the client
   * that owns it, so no caller can hold an engine and skip the gateway.
   */
  public static List<String> findEngineConstructionsOutsideClients(JavaClasses classes) {
    List<String> violations = new ArrayList<>();
    for (JavaClass javaClass : classes) {
      for (var call : javaClass.getConstructorCallsFromSelf()) {
        String target = call.getTargetOwner().getName();
        boolean engine = ENGINE_CLASSES.contains(target);
        boolean owner = CLIENT_CLASSES.contains(topLevelClassName(javaClass));
        if (engine && !owner) {
          violations.add(javaClass.getName() + " -> " + target);
        }
      }
    }
    violations.sort(String::compareTo);
    return violations;
  }

  /**
   * Finds legacy subjectless/scopeless search, pagination, aggregation, and DI read calls on {@link
   * SearchClient} (its sub-interfaces) or {@link SearchRepository} outside engine packages, grouped
   * by top-level class.
   */
  public static Map<String, List<String>> findLegacySubjectlessReads(JavaClasses classes) {
    Map<String, List<String>> violations = new TreeMap<>();
    for (JavaClass javaClass : classes) {
      if (!isEnginePackage(javaClass) && !isSearchClientInterface(javaClass)) {
        String owner = topLevelClassName(javaClass);
        for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
          if (isLegacySubjectlessSearchRead(call)) {
            violations
                .computeIfAbsent(owner, k -> new ArrayList<>())
                .add(
                    call.getOrigin().getName()
                        + ":"
                        + call.getLineNumber()
                        + " -> "
                        + call.getTargetOwner().getSimpleName()
                        + "."
                        + call.getName()
                        + "("
                        + call.getTarget().getRawParameterTypes().size()
                        + " args)");
          }
        }
      }
    }
    return violations;
  }

  /**
   * Scans compiled {@code .class} files under {@code classesDir} (outside engine packages) in a
   * single ASM pass for: (1) compile-time {@code null} passed to any {@link SubjectContext} or
   * {@link AccessScope} parameter of a search read/scope method, and (2) {@code INVOKEDYNAMIC}
   * method references targeting subjectless search reads, low-level escapes, or {@code
   * AccessScope::system} or its record constructor.
   */
  public static BytecodeViolations scanBytecode(Path classesDir) throws IOException {
    Map<String, List<String>> nullCalls = new TreeMap<>();
    Map<String, List<String>> methodRefs = new TreeMap<>();
    try (Stream<Path> paths = Files.walk(classesDir)) {
      for (Path classFile : paths.filter(p -> p.toString().endsWith(".class")).toList()) {
        try (InputStream in = Files.newInputStream(classFile)) {
          scanClassBytes(classesDir, in.readAllBytes(), nullCalls, methodRefs);
        }
      }
    }
    return new BytecodeViolations(nullCalls, methodRefs);
  }

  /** Scans a single class bytecode array for null arguments and unscoped method references. */
  public static BytecodeViolations scanBytecode(byte[] classBytes) {
    Map<String, List<String>> nullCalls = new TreeMap<>();
    Map<String, List<String>> methodRefs = new TreeMap<>();
    scanClassBytes(null, classBytes, nullCalls, methodRefs);
    return new BytecodeViolations(nullCalls, methodRefs);
  }

  /**
   * Enforces a per-class count ratchet: any class whose count exceeds its entry in {@code
   * allowedCounts} (defaulting to 0 for unlisted classes) is returned as a violation.
   */
  public static List<String> findCountExceedances(
      Map<String, Integer> actualCounts, Map<String, Integer> allowedCounts) {
    List<String> exceedances = new ArrayList<>();
    for (Map.Entry<String, Integer> entry : actualCounts.entrySet()) {
      int allowed = allowedCounts.getOrDefault(entry.getKey(), 0);
      if (entry.getValue() > allowed) {
        exceedances.add(
            entry.getKey() + " (actual=" + entry.getValue() + ", allowed=" + allowed + ")");
      }
    }
    exceedances.sort(String::compareTo);
    return exceedances;
  }

  public static Map<String, Integer> toCountMap(Map<String, List<String>> entries) {
    Map<String, Integer> counts = new TreeMap<>();
    entries.forEach((cls, list) -> counts.put(cls, list.size()));
    return counts;
  }

  private static boolean isEnginePackage(JavaClass javaClass) {
    String pkg = javaClass.getPackageName();
    return pkg.equals(ES_ENGINE_PKG)
        || pkg.startsWith(ES_ENGINE_PKG + ".")
        || pkg.equals(OS_ENGINE_PKG)
        || pkg.startsWith(OS_ENGINE_PKG + ".");
  }

  private static boolean isSearchClientInterface(JavaClass javaClass) {
    return javaClass.isEquivalentTo(SearchClient.class)
        || javaClass.isEquivalentTo(SearchManagementClient.class)
        || javaClass.isEquivalentTo(DataInsightAggregatorClient.class);
  }

  private static boolean isEngineImportExempt(JavaClass javaClass) {
    String pkg = javaClass.getPackageName();
    return isEnginePackage(javaClass)
        || pkg.equals(VECTOR_PKG)
        || pkg.startsWith(VECTOR_PKG + ".")
        || javaClass.isEquivalentTo(SearchClient.class);
  }

  private static String topLevelClassName(JavaClass javaClass) {
    String name = javaClass.getName();
    int dollar = name.indexOf('$');
    return dollar >= 0 ? name.substring(0, dollar) : name;
  }

  private static boolean isSearchEscapeOwner(JavaMethodCall call) {
    JavaClass owner = call.getTargetOwner();
    return owner.isAssignableTo(SearchClient.class)
        || owner.isAssignableTo(SearchManagementClient.class)
        || owner.isAssignableTo(SearchRepository.class);
  }

  private static boolean isLegacySubjectlessSearchRead(JavaMethodCall call) {
    boolean legacy = false;
    if (READ_METHODS.contains(call.getName())) {
      JavaClass owner = call.getTargetOwner();
      boolean searchReadOwner =
          owner.isAssignableTo(SearchClient.class)
              || owner.isAssignableTo(SearchManagementClient.class)
              || owner.isAssignableTo(DataInsightAggregatorClient.class)
              || owner.isAssignableTo(SearchRepository.class);
      if (searchReadOwner) {
        boolean hasScopeOrSubject =
            call.getTarget().getRawParameterTypes().stream()
                .anyMatch(
                    param ->
                        param.isEquivalentTo(SubjectContext.class)
                            || param.isEquivalentTo(AccessScope.class));
        legacy = !hasScopeOrSubject;
      }
    }
    return legacy;
  }

  private static void scanClassBytes(
      Path classesDir,
      byte[] bytes,
      Map<String, List<String>> nullCalls,
      Map<String, List<String>> methodRefs) {
    ClassReader reader = new ClassReader(bytes);
    String name = reader.getClassName().replace('/', '.');
    if (!name.startsWith(ES_ENGINE_PKG + ".") && !name.startsWith(OS_ENGINE_PKG + ".")) {
      ClassNode node = new ClassNode();
      reader.accept(node, ClassReader.SKIP_FRAMES);
      String owner = name.split("\\$", 2)[0];
      List<String> nullArguments = new ArrayList<>();
      List<String> references = new ArrayList<>();
      for (MethodNode method : node.methods) {
        scanMethod(classesDir, node.name, method, nullArguments, references);
      }
      if (!nullArguments.isEmpty()) {
        nullCalls.computeIfAbsent(owner, k -> new ArrayList<>()).addAll(nullArguments);
      }
      if (!references.isEmpty()) {
        methodRefs.computeIfAbsent(owner, k -> new ArrayList<>()).addAll(references);
      }
    }
  }

  private static void scanMethod(
      Path classesDir,
      String owner,
      MethodNode method,
      List<String> nullCalls,
      List<String> methodRefs) {
    Frame<BasicValue>[] frames = null;
    int line = -1;
    for (int i = 0; i < method.instructions.size(); i++) {
      AbstractInsnNode instruction = method.instructions.get(i);
      if (instruction instanceof LineNumberNode source) {
        line = source.line;
      } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
        for (Object arg : dynamic.bsmArgs) {
          if (arg instanceof Handle handle && isUnscopedMethodRef(classesDir, handle)) {
            methodRefs.add(
                method.name
                    + ":"
                    + line
                    + " -> "
                    + simpleName(handle.getOwner())
                    + "::"
                    + handle.getName());
          }
        }
      } else if (instruction instanceof MethodInsnNode call && guardedCall(classesDir, call)) {
        if (frames == null) {
          frames = analyze(owner, method);
        }
        if (frames[i] != null) {
          recordNullArguments(method.name, line, call, frames[i], nullCalls);
        }
      }
    }
  }

  private static boolean guardedCall(Path classesDir, MethodInsnNode call) {
    return (READ_METHODS.contains(call.name) || call.name.equals("forUser"))
        && Arrays.stream(Type.getArgumentTypes(call.desc))
            .anyMatch(SearchAccessBoundaryRules::isScopeParameter)
        && isSearchOwner(classesDir, call.owner);
  }

  private static boolean isScopeParameter(Type type) {
    return ACCESS_SCOPE_DESC.equals(type.getDescriptor())
        || SUBJECT_CONTEXT_DESC.equals(type.getDescriptor());
  }

  private static String simpleName(String internalName) {
    return internalName.substring(internalName.lastIndexOf('/') + 1);
  }

  private static boolean isUnscopedMethodRef(Path classesDir, Handle handle) {
    String owner = handle.getOwner();
    String name = handle.getName();
    boolean system =
        (ACCESS_SCOPE_INTERNAL.equals(owner) && "system".equals(name))
            || (Type.getInternalName(AccessScope.System.class).equals(owner)
                && handle.getTag() == Opcodes.H_NEWINVOKESPECIAL
                && "<init>".equals(name));
    boolean unscopedRead =
        READ_METHODS.contains(name)
            && Arrays.stream(Type.getArgumentTypes(handle.getDesc()))
                .noneMatch(SearchAccessBoundaryRules::isScopeParameter);
    return system
        || ((ESCAPE_METHODS.contains(name) || unscopedRead)
            && !GATEWAY_INTERNAL.equals(owner)
            && isSearchOwner(classesDir, owner));
  }

  private static boolean isSearchOwner(Path classesDir, String owner) {
    boolean matches = owner != null && SEARCH_OWNER_INTERNAL_NAMES.contains(owner);
    if (!matches && owner != null && !owner.startsWith("[") && !owner.startsWith("java/")) {
      String fileName = owner + ".class";
      Path file = classesDir == null ? null : classesDir.resolve(fileName);
      try (InputStream bytes =
          file != null && Files.isRegularFile(file)
              ? Files.newInputStream(file)
              : SearchAccessBoundaryRules.class.getClassLoader().getResourceAsStream(fileName)) {
        if (bytes == null) {
          throw new IllegalStateException("Missing search boundary dependency " + owner);
        }
        ClassReader type = new ClassReader(bytes);
        matches =
            isSearchOwner(classesDir, type.getSuperName())
                || Arrays.stream(type.getInterfaces())
                    .anyMatch(parent -> isSearchOwner(classesDir, parent));
      } catch (IOException e) {
        throw new UncheckedIOException("Cannot read search boundary dependency " + owner, e);
      }
    }
    return matches;
  }

  private static Frame<BasicValue>[] analyze(String owner, MethodNode method) {
    try {
      return new Analyzer<>(new NullInterpreter()).analyze(owner, method);
    } catch (AnalyzerException e) {
      throw new IllegalStateException(
          "Cannot analyze " + owner + "." + method.name + method.desc, e);
    }
  }

  private static void recordNullArguments(
      String method,
      int line,
      MethodInsnNode call,
      Frame<BasicValue> frame,
      List<String> nullCalls) {
    Type[] args = Type.getArgumentTypes(call.desc);
    int start = frame.getStackSize() - args.length;
    for (int i = 0; i < args.length; i++) {
      if (isScopeParameter(args[i]) && NullInterpreter.NULL.equals(frame.getStack(start + i))) {
        nullCalls.add(
            method
                + ":"
                + line
                + " passes null "
                + args[i].getClassName()
                + " to "
                + simpleName(call.owner)
                + "."
                + call.name);
      }
    }
  }

  private static final class NullInterpreter extends BasicInterpreter {
    private static final BasicValue NULL = new BasicValue(BasicInterpreter.NULL_TYPE);

    private NullInterpreter() {
      super(Opcodes.ASM9);
    }

    @Override
    public BasicValue newOperation(AbstractInsnNode insn) throws AnalyzerException {
      return insn.getOpcode() == Opcodes.ACONST_NULL ? NULL : super.newOperation(insn);
    }

    @Override
    public BasicValue unaryOperation(AbstractInsnNode insn, BasicValue value)
        throws AnalyzerException {
      return insn.getOpcode() == Opcodes.CHECKCAST && NULL.equals(value)
          ? NULL
          : super.unaryOperation(insn, value);
    }

    @Override
    public BasicValue merge(BasicValue left, BasicValue right) {
      return left.isReference() && right.isReference() && !left.equals(right)
          ? BasicValue.REFERENCE_VALUE
          : super.merge(left, right);
    }
  }
}
