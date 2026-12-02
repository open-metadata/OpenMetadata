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
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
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
          "buildDIChart");

  private static final Set<String> SEARCH_OWNER_INTERNAL_NAMES =
      Set.of(
          Type.getInternalName(SearchClient.class),
          Type.getInternalName(SearchManagementClient.class),
          Type.getInternalName(AggregationManagementClient.class),
          Type.getInternalName(DataInsightAggregatorClient.class),
          Type.getInternalName(SearchRepository.class),
          Type.getInternalName(ScopedSearchClient.class),
          Type.getInternalName(AccessScope.class));

  private static final String SUBJECT_CONTEXT_DESC = Type.getDescriptor(SubjectContext.class);
  private static final String ACCESS_SCOPE_DESC = Type.getDescriptor(AccessScope.class);
  private static final String ACCESS_SCOPE_INTERNAL = Type.getInternalName(AccessScope.class);
  private static final String SCOPED_CLIENT_INTERNAL =
      Type.getInternalName(ScopedSearchClient.class);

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

  /** Counts {@link AccessScope#system(String)} calls per top-level class. */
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
    }
    return counts;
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
   * AccessScope::system}.
   */
  public static BytecodeViolations scanBytecode(Path classesDir) throws IOException {
    Map<String, List<String>> nullCalls = new TreeMap<>();
    Map<String, List<String>> methodRefs = new TreeMap<>();
    try (Stream<Path> paths = Files.walk(classesDir)) {
      for (Path classFile : paths.filter(p -> p.toString().endsWith(".class")).toList()) {
        try (InputStream in = Files.newInputStream(classFile)) {
          scanClassBytes(in.readAllBytes(), nullCalls, methodRefs);
        }
      }
    }
    return new BytecodeViolations(nullCalls, methodRefs);
  }

  /** Scans a single class bytecode array for null arguments and unscoped method references. */
  public static BytecodeViolations scanBytecode(byte[] classBytes) {
    Map<String, List<String>> nullCalls = new TreeMap<>();
    Map<String, List<String>> methodRefs = new TreeMap<>();
    scanClassBytes(classBytes, nullCalls, methodRefs);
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
        || javaClass.isEquivalentTo(AggregationManagementClient.class)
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
              || owner.isAssignableTo(AggregationManagementClient.class)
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
      byte[] classBytes,
      Map<String, List<String>> nullViolations,
      Map<String, List<String>> methodRefViolations) {
    ClassReader reader = new ClassReader(classBytes);
    reader.accept(
        new NullScopeArgClassVisitor(nullViolations, methodRefViolations), ClassReader.SKIP_FRAMES);
  }

  private static final class NullScopeArgClassVisitor extends ClassVisitor {
    private final Map<String, List<String>> nullViolations;
    private final Map<String, List<String>> methodRefViolations;
    private String topLevelOwner;
    private boolean skipClass;

    private NullScopeArgClassVisitor(
        Map<String, List<String>> nullViolations, Map<String, List<String>> methodRefViolations) {
      super(Opcodes.ASM9);
      this.nullViolations = nullViolations;
      this.methodRefViolations = methodRefViolations;
    }

    @Override
    public void visit(
        int version,
        int access,
        String name,
        String signature,
        String superName,
        String[] interfaces) {
      String dotted = name.replace('/', '.');
      int dollar = dotted.indexOf('$');
      this.topLevelOwner = dollar >= 0 ? dotted.substring(0, dollar) : dotted;
      this.skipClass =
          topLevelOwner.startsWith(ES_ENGINE_PKG + ".")
              || topLevelOwner.startsWith(OS_ENGINE_PKG + ".");
    }

    @Override
    public MethodVisitor visitMethod(
        int access, String name, String descriptor, String signature, String[] exceptions) {
      return skipClass
          ? null
          : new NullScopeArgMethodVisitor(topLevelOwner, name, nullViolations, methodRefViolations);
    }
  }

  /**
   * Lightweight intra-block JVM operand stack / local tracker that flags {@code ACONST_NULL} (and
   * null-assigned locals reloaded in the same basic block) passed into any {@link SubjectContext}
   * or {@link AccessScope} parameter of a search read or scope factory call, plus {@code
   * INVOKEDYNAMIC} method references to unscoped search reads, escapes, or {@code
   * AccessScope::system}.
   */
  private static final class NullScopeArgMethodVisitor extends MethodVisitor {
    private final String ownerClass;
    private final String methodName;
    private final Map<String, List<String>> violations;
    private final Map<String, List<String>> methodRefViolations;
    private final Deque<Boolean> stack = new ArrayDeque<>();
    private final Map<Integer, Boolean> localIsNull = new HashMap<>();
    private final Set<Label> branchTargets = new HashSet<>();
    private int currentLine = -1;

    private NullScopeArgMethodVisitor(
        String ownerClass,
        String methodName,
        Map<String, List<String>> violations,
        Map<String, List<String>> methodRefViolations) {
      super(Opcodes.ASM9);
      this.ownerClass = ownerClass;
      this.methodName = methodName;
      this.violations = violations;
      this.methodRefViolations = methodRefViolations;
    }

    @Override
    public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
      branchTargets.add(handler);
    }

    @Override
    public void visitLineNumber(int line, Label start) {
      currentLine = line;
    }

    @Override
    public void visitLabel(Label label) {
      if (branchTargets.contains(label)) {
        stack.clear();
        localIsNull.clear();
      }
    }

    @Override
    public void visitInsn(int opcode) {
      if (opcode == Opcodes.ACONST_NULL) {
        stack.push(Boolean.TRUE);
      } else if (opcode == Opcodes.DUP) {
        stack.push(stack.isEmpty() ? Boolean.FALSE : stack.peek());
      } else if (opcode == Opcodes.POP) {
        popSafe();
      } else if (opcode == Opcodes.POP2) {
        popSafe();
        popSafe();
      } else if (opcode == Opcodes.SWAP) {
        Boolean top = popSafe();
        Boolean second = popSafe();
        stack.push(top);
        stack.push(second);
      } else if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.DCONST_1) {
        stack.push(Boolean.FALSE);
      } else if (opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD) {
        popSafe();
        popSafe();
        stack.push(Boolean.FALSE);
      } else if (opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE) {
        popSafe();
        popSafe();
        popSafe();
      } else if (opcode >= Opcodes.IADD && opcode <= Opcodes.LXOR
          || opcode >= Opcodes.LCMP && opcode <= Opcodes.DCMPG) {
        popSafe();
        popSafe();
        stack.push(Boolean.FALSE);
      } else if (opcode == Opcodes.ARRAYLENGTH
          || (opcode >= Opcodes.INEG && opcode <= Opcodes.DNEG)
          || (opcode >= Opcodes.I2L && opcode <= Opcodes.I2S)) {
        popSafe();
        stack.push(Boolean.FALSE);
      } else if (opcode == Opcodes.MONITORENTER
          || opcode == Opcodes.MONITOREXIT
          || opcode == Opcodes.ATHROW
          || (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN)) {
        stack.clear();
      } else if (opcode == Opcodes.DUP_X1 || opcode == Opcodes.DUP_X2 || opcode == Opcodes.DUP2) {
        stack.clear();
      }
    }

    @Override
    public void visitIntInsn(int opcode, int operand) {
      if (opcode == Opcodes.NEWARRAY) {
        popSafe();
      }
      stack.push(Boolean.FALSE);
    }

    @Override
    public void visitVarInsn(int opcode, int varIndex) {
      if (opcode == Opcodes.ALOAD) {
        stack.push(localIsNull.getOrDefault(varIndex, Boolean.FALSE));
      } else if (opcode == Opcodes.ASTORE) {
        localIsNull.put(varIndex, popSafe());
      } else if (opcode >= Opcodes.ILOAD && opcode <= Opcodes.DLOAD) {
        stack.push(Boolean.FALSE);
      } else if (opcode >= Opcodes.ISTORE && opcode <= Opcodes.DSTORE) {
        popSafe();
        localIsNull.put(varIndex, Boolean.FALSE);
      }
    }

    @Override
    public void visitTypeInsn(int opcode, String type) {
      if (opcode == Opcodes.NEW) {
        stack.push(Boolean.FALSE);
      } else if (opcode == Opcodes.ANEWARRAY || opcode == Opcodes.INSTANCEOF) {
        popSafe();
        stack.push(Boolean.FALSE);
      }
      // CHECKCAST preserves nullability of the top stack reference.
    }

    @Override
    public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
      if (opcode == Opcodes.GETSTATIC) {
        stack.push(Boolean.FALSE);
      } else if (opcode == Opcodes.PUTSTATIC) {
        popSafe();
      } else if (opcode == Opcodes.GETFIELD) {
        popSafe();
        stack.push(Boolean.FALSE);
      } else if (opcode == Opcodes.PUTFIELD) {
        popSafe();
        popSafe();
      }
    }

    @Override
    public void visitLdcInsn(Object value) {
      stack.push(Boolean.FALSE);
    }

    @Override
    public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
      for (int i = 0; i < numDimensions; i++) {
        popSafe();
      }
      stack.push(Boolean.FALSE);
    }

    @Override
    public void visitJumpInsn(int opcode, Label label) {
      branchTargets.add(label);
      if (opcode == Opcodes.IFEQ
          || opcode == Opcodes.IFNE
          || opcode == Opcodes.IFLT
          || opcode == Opcodes.IFGE
          || opcode == Opcodes.IFGT
          || opcode == Opcodes.IFLE
          || opcode == Opcodes.IFNULL
          || opcode == Opcodes.IFNONNULL) {
        popSafe();
      } else if (opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE) {
        popSafe();
        popSafe();
      } else {
        stack.clear();
      }
    }

    @Override
    public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
      branchTargets.add(dflt);
      for (Label label : labels) {
        branchTargets.add(label);
      }
      stack.clear();
    }

    @Override
    public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
      branchTargets.add(dflt);
      for (Label label : labels) {
        branchTargets.add(label);
      }
      stack.clear();
    }

    @Override
    public void visitInvokeDynamicInsn(
        String name,
        String descriptor,
        Handle bootstrapMethodHandle,
        Object... bootstrapMethodArguments) {
      for (Object arg : bootstrapMethodArguments) {
        if (arg instanceof Handle handle && isUnscopedMethodRefHandle(handle)) {
          String targetOwner = handle.getOwner();
          methodRefViolations
              .computeIfAbsent(ownerClass, k -> new ArrayList<>())
              .add(
                  methodName
                      + ":"
                      + currentLine
                      + " -> "
                      + targetOwner.substring(targetOwner.lastIndexOf('/') + 1)
                      + "::"
                      + handle.getName());
        }
      }
      Type[] args = Type.getArgumentTypes(descriptor);
      for (int i = 0; i < args.length; i++) {
        popSafe();
      }
      if (Type.getReturnType(descriptor).getSort() != Type.VOID) {
        stack.push(Boolean.FALSE);
      }
    }

    private boolean isUnscopedMethodRefHandle(Handle handle) {
      String owner = handle.getOwner();
      String targetName = handle.getName();
      boolean forbidden = false;
      if (ACCESS_SCOPE_INTERNAL.equals(owner) && "system".equals(targetName)) {
        forbidden = true;
      } else if (SEARCH_OWNER_INTERNAL_NAMES.contains(owner)
          && !SCOPED_CLIENT_INTERNAL.equals(owner)
          && !ACCESS_SCOPE_INTERNAL.equals(owner)) {
        if (ESCAPE_METHODS.contains(targetName)) {
          forbidden = true;
        } else if (READ_METHODS.contains(targetName)) {
          boolean hasScopeOrSubject = false;
          for (Type param : Type.getArgumentTypes(handle.getDesc())) {
            String desc = param.getDescriptor();
            if (SUBJECT_CONTEXT_DESC.equals(desc) || ACCESS_SCOPE_DESC.equals(desc)) {
              hasScopeOrSubject = true;
            }
          }
          forbidden = !hasScopeOrSubject;
        }
      }
      return forbidden;
    }

    @Override
    public void visitMethodInsn(
        int opcode, String owner, String name, String descriptor, boolean isInterface) {
      Type[] argTypes = Type.getArgumentTypes(descriptor);
      boolean[] argIsNull = new boolean[argTypes.length];
      for (int i = argTypes.length - 1; i >= 0; i--) {
        argIsNull[i] = Boolean.TRUE.equals(popSafe());
      }
      if (opcode != Opcodes.INVOKESTATIC) {
        popSafe();
      }

      if (SEARCH_OWNER_INTERNAL_NAMES.contains(owner) && isGuardedNullArgTarget(name)) {
        for (int i = 0; i < argTypes.length; i++) {
          String argDesc = argTypes[i].getDescriptor();
          if (argIsNull[i]
              && (SUBJECT_CONTEXT_DESC.equals(argDesc) || ACCESS_SCOPE_DESC.equals(argDesc))) {
            violations
                .computeIfAbsent(ownerClass, k -> new ArrayList<>())
                .add(
                    methodName
                        + ":"
                        + currentLine
                        + " passes null "
                        + argTypes[i].getClassName()
                        + " to "
                        + owner.substring(owner.lastIndexOf('/') + 1)
                        + "."
                        + name);
          }
        }
      }

      if (Type.getReturnType(descriptor).getSort() != Type.VOID) {
        stack.push(Boolean.FALSE);
      }
    }

    private boolean isGuardedNullArgTarget(String targetMethod) {
      return READ_METHODS.contains(targetMethod)
          || "forScope".equals(targetMethod)
          || "forUser".equals(targetMethod)
          || "aggregateScoped".equals(targetMethod)
          || "getEntityTypeCountsScoped".equals(targetMethod)
          || "buildDIChartScoped".equals(targetMethod);
    }

    private Boolean popSafe() {
      return stack.isEmpty() ? Boolean.FALSE : stack.pop();
    }
  }
}
