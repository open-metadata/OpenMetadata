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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reusable static ratchet scanner for the {@link SearchClient} / {@link AccessScope} read
 * boundary. Published via {@code openmetadata-service}'s test-jar so {@code openmetadata-mcp} and
 * downstream distributions can enforce the same per-file count limits over their own Java sources.
 */
public final class SearchAccessBoundaryScanner {

  private static final Pattern RAW_CLIENT_IMPORT =
      Pattern.compile("^import\\s+(es\\.co\\.elastic\\.clients|os\\.org\\.opensearch\\.client)\\.");

  private static final Pattern ESCAPE_CALL =
      Pattern.compile("\\.(getHighLevelClient|getLowLevelClient|rawSearchRequest)\\(");

  private static final Pattern SYSTEM_SCOPE_CALL =
      Pattern.compile("\\bAccessScope\\s*\\.\\s*system\\s*\\(");

  private static final Pattern SCOPED_CLIENT_DECLARATION =
      Pattern.compile("\\bScopedSearchClient\\s+([A-Za-z_]\\w*)(?!\\s*\\()");

  private static final Pattern UNSCOPED_CLIENT_DECLARATION =
      Pattern.compile("\\bSearchClient\\s+([A-Za-z_]\\w*)(?!\\s*\\()");

  private static final Pattern NON_SEARCH_REPO_DECLARATION =
      Pattern.compile(
          "\\b(?:EntityRepository|EntityTimeSeriesRepository|EntityTimeSeriesDAO|CollectionDAO\\.[A-Za-z_]\\w*DAO)\\s*(?:<[^>]*>\\s*)?([A-Za-z_]\\w*)(?!\\s*\\()");

  private static final Pattern SCOPED_VAR_DECLARATION =
      Pattern.compile(
          "\\bvar\\s+([A-Za-z_]\\w*)\\s*=\\s*[^;]*(?:\\.forScope\\(|new\\s+ScopedSearchClient\\()");

  private static final Pattern ANY_VAR_DECLARATION =
      Pattern.compile("\\bvar\\s+([A-Za-z_]\\w*)\\s*=");

  private static final Pattern NULL_SUBJECT_OR_SCOPE_DECL =
      Pattern.compile(
          "\\b(?:SubjectContext|AccessScope)\\s+([A-Za-z_]\\w*)\\s*=\\s*(?:\\(\\s*[A-Za-z0-9_.<>?]+\\s*\\)\\s*)*null\\b");

  private static final Pattern READ_METHOD_CALL =
      Pattern.compile(
          "\\.\\s*(search|searchForExport|previewSearch|searchBySourceUrl|searchByField"
              + "|searchByFieldWithOptions|searchByTerms|listWithOffset|listWithDeepPagination"
              + "|aggregate|genericAggregation|getEntityTypeCounts|buildDIChart)\\s*\\(");

  private static final Pattern READ_METHOD_REF =
      Pattern.compile(
          "([A-Za-z_][\\w.$()]*)\\s*::\\s*(search|searchForExport|previewSearch|searchBySourceUrl"
              + "|searchByField|searchByFieldWithOptions|searchByTerms|listWithOffset"
              + "|listWithDeepPagination|aggregate|genericAggregation|getEntityTypeCounts"
              + "|buildDIChart)\\b");

  private static final Pattern LITERAL_NULL_ARG =
      Pattern.compile("^(?:\\(\\s*[A-Za-z0-9_.<>?]+\\s*\\)\\s*)*null$");

  private static final Pattern SIMPLE_IDENTIFIER = Pattern.compile("^[A-Za-z_]\\w*$");

  private SearchAccessBoundaryScanner() {}

  public record ReadBoundaryViolations(
      List<String> literalNullCalls,
      List<String> legacySubjectlessCalls,
      List<String> methodReferenceCalls) {}

  public record ScanReport(
      Map<String, Integer> rawImportCounts,
      Map<String, Integer> escapeCallCounts,
      Map<String, Integer> systemScopeCallCounts,
      Map<String, List<String>> literalNullCallsByFile,
      Map<String, List<String>> legacySubjectlessCallsByFile,
      Map<String, List<String>> methodReferenceCallsByFile) {}

  private record VarDecl(
      String name, boolean flag, int scopeStart, int scopeEnd, boolean classField) {}

  /** Scans all Java source files under {@code javaRoot} for search access boundary violations. */
  public static ScanReport scanDirectory(Path javaRoot) throws IOException {
    Map<String, Integer> rawImportCounts = new TreeMap<>();
    Map<String, Integer> escapeCallCounts = new TreeMap<>();
    Map<String, Integer> systemScopeCounts = new TreeMap<>();
    Map<String, List<String>> literalNullByFile = new TreeMap<>();
    Map<String, List<String>> legacySubjectlessByFile = new TreeMap<>();
    Map<String, List<String>> methodRefByFile = new TreeMap<>();

    try (Stream<Path> paths = Files.walk(javaRoot)) {
      for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
        String rel = javaRoot.relativize(file).toString().replace('\\', '/');
        String content = Files.readString(file);
        String stripped = stripCommentsAndLiterals(content);

        if (!isEngineImportExempt(rel)) {
          int imports = countRawClientImports(content);
          if (imports > 0) {
            rawImportCounts.put(rel, imports);
          }
        }

        if (!isEnginePackage(rel)) {
          int escapes = countMatches(ESCAPE_CALL, stripped);
          if (escapes > 0) {
            escapeCallCounts.put(rel, escapes);
          }
          ReadBoundaryViolations violations = findReadBoundaryViolationsStripped(stripped);
          if (!violations.literalNullCalls().isEmpty()) {
            literalNullByFile.put(rel, violations.literalNullCalls());
          }
          if (!violations.legacySubjectlessCalls().isEmpty()) {
            legacySubjectlessByFile.put(rel, violations.legacySubjectlessCalls());
          }
          if (!violations.methodReferenceCalls().isEmpty()) {
            methodRefByFile.put(rel, violations.methodReferenceCalls());
          }
        }

        int systemCalls = countMatches(SYSTEM_SCOPE_CALL, stripped);
        if (systemCalls > 0) {
          systemScopeCounts.put(rel, systemCalls);
        }
      }
    }

    return new ScanReport(
        rawImportCounts,
        escapeCallCounts,
        systemScopeCounts,
        literalNullByFile,
        legacySubjectlessByFile,
        methodRefByFile);
  }

  /**
   * Enforces a per-file count ratchet: any file whose count exceeds its entry in {@code
   * allowedCounts} (defaulting to 0 for unlisted files) is returned as a violation.
   */
  public static List<String> findCountExceedances(
      Map<String, Integer> actualCounts, Map<String, Integer> allowedCounts) {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, Integer> entry : actualCounts.entrySet()) {
      int allowed = allowedCounts.getOrDefault(entry.getKey(), 0);
      if (entry.getValue() > allowed) {
        violations.add(
            entry.getKey() + " (actual=" + entry.getValue() + ", allowed=" + allowed + ")");
      }
    }
    return violations;
  }

  public static ReadBoundaryViolations findReadBoundaryViolations(String source) {
    return findReadBoundaryViolationsStripped(stripCommentsAndLiterals(source));
  }

  private static ReadBoundaryViolations findReadBoundaryViolationsStripped(String stripped) {
    List<VarDecl> clientDecls = collectClientVarDeclarations(stripped);
    List<VarDecl> nonSearchRepoDecls =
        collectSimpleDeclarations(stripped, NON_SEARCH_REPO_DECLARATION);
    List<VarDecl> nullSubjectDecls = collectNullSubjectDeclarations(stripped);
    List<String> literalNullCalls = new ArrayList<>();
    List<String> legacySubjectlessCalls = new ArrayList<>();
    List<String> methodReferenceCalls = new ArrayList<>();

    Matcher matcher = READ_METHOD_CALL.matcher(stripped);
    while (matcher.find()) {
      String method = matcher.group(1);
      int dotIndex = matcher.start();
      int openParen = matcher.end() - 1;
      List<String> args = parseArguments(stripped, openParen);
      if (args == null) {
        continue;
      }
      String receiver = extractReceiver(stripped, dotIndex);
      boolean scopedReceiver = isScopedReceiver(receiver, dotIndex, clientDecls);
      int arity = args.size();

      int subjectIndex = subjectArgumentIndex(method, arity);
      if (!isNonSearchPaginationReceiver(method, receiver, dotIndex, nonSearchRepoDecls)) {
        if (subjectIndex >= 0
            && isNullArgument(args.get(subjectIndex), dotIndex, nullSubjectDecls)) {
          literalNullCalls.add(
              method + "(" + arity + " args): " + receiver + "." + method + "(...)");
        } else if (!scopedReceiver && isLegacySubjectlessOverload(method, arity)) {
          legacySubjectlessCalls.add(
              method + "(" + arity + " args): " + receiver + "." + method + "(...)");
        }
      }
    }

    Matcher refMatcher = READ_METHOD_REF.matcher(stripped);
    while (refMatcher.find()) {
      String receiver = refMatcher.group(1);
      String method = refMatcher.group(2);
      int pos = refMatcher.start();
      if (!isScopedReceiver(receiver, pos, clientDecls)
          && !isNonSearchPaginationReceiver(method, receiver, pos, nonSearchRepoDecls)) {
        methodReferenceCalls.add(receiver + "::" + method);
      }
    }

    return new ReadBoundaryViolations(
        literalNullCalls, legacySubjectlessCalls, methodReferenceCalls);
  }

  private static boolean isEnginePackage(String rel) {
    return rel.startsWith("org/openmetadata/service/search/elasticsearch/")
        || rel.startsWith("org/openmetadata/service/search/opensearch/");
  }

  private static boolean isEngineImportExempt(String rel) {
    return isEnginePackage(rel)
        || rel.startsWith("org/openmetadata/service/search/vector/")
        || rel.equals("org/openmetadata/service/search/SearchClient.java");
  }

  private static int countRawClientImports(String content) {
    int count = 0;
    for (String line : content.split("\\R")) {
      if (RAW_CLIENT_IMPORT.matcher(line).find()) {
        count++;
      }
    }
    return count;
  }

  private static int countMatches(Pattern pattern, String text) {
    int count = 0;
    Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      count++;
    }
    return count;
  }

  private static List<VarDecl> collectClientVarDeclarations(String stripped) {
    List<VarDecl> decls = new ArrayList<>();
    Set<Integer> scopedVarPositions = new HashSet<>();

    Matcher explicitScoped = SCOPED_CLIENT_DECLARATION.matcher(stripped);
    while (explicitScoped.find()) {
      decls.add(buildDeclaration(stripped, explicitScoped.group(1), true, explicitScoped.start()));
    }
    Matcher inferredScoped = SCOPED_VAR_DECLARATION.matcher(stripped);
    while (inferredScoped.find()) {
      scopedVarPositions.add(inferredScoped.start());
      decls.add(buildDeclaration(stripped, inferredScoped.group(1), true, inferredScoped.start()));
    }
    Matcher explicitUnscoped = UNSCOPED_CLIENT_DECLARATION.matcher(stripped);
    while (explicitUnscoped.find()) {
      decls.add(
          buildDeclaration(stripped, explicitUnscoped.group(1), false, explicitUnscoped.start()));
    }
    Matcher anyVar = ANY_VAR_DECLARATION.matcher(stripped);
    while (anyVar.find()) {
      if (!scopedVarPositions.contains(anyVar.start())) {
        decls.add(buildDeclaration(stripped, anyVar.group(1), false, anyVar.start()));
      }
    }
    return decls;
  }

  private static List<VarDecl> collectSimpleDeclarations(String stripped, Pattern pattern) {
    List<VarDecl> decls = new ArrayList<>();
    Matcher matcher = pattern.matcher(stripped);
    while (matcher.find()) {
      decls.add(buildDeclaration(stripped, matcher.group(1), true, matcher.start()));
    }
    return decls;
  }

  private static List<VarDecl> collectNullSubjectDeclarations(String stripped) {
    List<VarDecl> decls = new ArrayList<>();
    Matcher matcher = NULL_SUBJECT_OR_SCOPE_DECL.matcher(stripped);
    while (matcher.find()) {
      String name = matcher.group(1);
      VarDecl raw = buildDeclaration(stripped, name, true, matcher.start());
      // Narrow scopeEnd to the first subsequent reassignment to `name` in the block, if any.
      int effectiveEnd = findFirstReassignment(stripped, name, matcher.end(), raw.scopeEnd());
      decls.add(new VarDecl(name, true, raw.scopeStart(), effectiveEnd, raw.classField()));
    }
    return decls;
  }

  private static int findFirstReassignment(String source, String name, int from, int to) {
    Pattern assign = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=(?!=)");
    Matcher matcher = assign.matcher(source);
    matcher.region(Math.min(from, source.length()), Math.min(to, source.length()));
    return matcher.find() ? matcher.start() : to;
  }

  private static VarDecl buildDeclaration(String source, String name, boolean flag, int declStart) {
    int enclosingParen = findEnclosingOpenParen(source, declStart);
    VarDecl decl;
    if (enclosingParen >= 0) {
      int closeParen = findMatchingCloseChar(source, enclosingParen, '(', ')');
      int scopeEnd = closeParen >= 0 ? findParameterScopeEnd(source, closeParen) : source.length();
      decl = new VarDecl(name, flag, declStart, scopeEnd, false);
    } else {
      int[] enclosingBlock = findEnclosingBraceSpan(source, declStart);
      boolean isClassField = enclosingBlock[0] >= 0 && isClassLikeBlock(source, enclosingBlock[0]);
      int scopeStart = isClassField ? enclosingBlock[0] : declStart;
      int scopeEnd = enclosingBlock[1];
      decl = new VarDecl(name, flag, scopeStart, scopeEnd, isClassField);
    }
    return decl;
  }

  private static int findEnclosingOpenParen(String source, int pos) {
    int parenDepth = 0;
    int braceDepth = 0;
    int found = -1;
    for (int i = pos - 1; i >= 0 && found < 0; i--) {
      char c = source.charAt(i);
      if (c == ')') {
        parenDepth++;
      } else if (c == '(') {
        if (parenDepth == 0 && braceDepth == 0) {
          found = i;
        } else {
          parenDepth = Math.max(0, parenDepth - 1);
        }
      } else if (c == '}') {
        braceDepth++;
      } else if (c == '{') {
        if (braceDepth == 0) {
          break;
        }
        braceDepth--;
      } else if (c == ';' && parenDepth == 0 && braceDepth == 0) {
        break;
      }
    }
    return found;
  }

  private static int findParameterScopeEnd(String source, int closeParen) {
    int result = closeParen;
    boolean sawArrow = false;
    int parenDepth = 0;
    for (int i = closeParen + 1; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c == '{' && parenDepth == 0) {
        int closeBrace = findMatchingCloseChar(source, i, '{', '}');
        result = closeBrace >= 0 ? closeBrace : source.length();
        break;
      } else if (c == '-' && i + 1 < source.length() && source.charAt(i + 1) == '>') {
        sawArrow = true;
        i++;
      } else if (c == ';') {
        result = sawArrow ? i : closeParen;
        break;
      } else if (c == '(') {
        parenDepth++;
      } else if (c == ')') {
        if (parenDepth == 0) {
          result = sawArrow ? i : closeParen;
          break;
        }
        parenDepth--;
      } else if (c == ',' && parenDepth == 0 && sawArrow) {
        result = i;
        break;
      }
    }
    return result;
  }

  private static int[] findEnclosingBraceSpan(String source, int pos) {
    int braceDepth = 0;
    int openBrace = -1;
    for (int i = pos - 1; i >= 0 && openBrace < 0; i--) {
      char c = source.charAt(i);
      if (c == '}') {
        braceDepth++;
      } else if (c == '{') {
        if (braceDepth == 0) {
          openBrace = i;
        } else {
          braceDepth--;
        }
      }
    }
    int closeBrace =
        openBrace >= 0 ? findMatchingCloseChar(source, openBrace, '{', '}') : source.length();
    if (closeBrace < 0) {
      closeBrace = source.length();
    }
    return new int[] {openBrace, closeBrace};
  }

  private static int findMatchingCloseChar(String source, int openIndex, char open, char close) {
    int depth = 0;
    int result = -1;
    for (int i = openIndex; i < source.length() && result < 0; i++) {
      char c = source.charAt(i);
      if (c == open) {
        depth++;
      } else if (c == close) {
        depth--;
        if (depth == 0) {
          result = i;
        }
      }
    }
    return result;
  }

  private static boolean isClassLikeBlock(String source, int openBrace) {
    int i = openBrace - 1;
    while (i >= 0
        && source.charAt(i) != ';'
        && source.charAt(i) != '{'
        && source.charAt(i) != '}') {
      i--;
    }
    String header = source.substring(i + 1, openBrace);
    return Pattern.compile("\\b(class|interface|enum|record)\\b").matcher(header).find();
  }

  private static int subjectArgumentIndex(String method, int arity) {
    return switch (method) {
      case "search", "searchForExport", "searchBySourceUrl" -> arity == 2 ? 1 : -1;
      case "previewSearch" -> arity == 3 ? 1 : -1;
      case "searchByField" -> arity == 7 ? 6 : -1;
      case "searchByFieldWithOptions" -> arity == 10 ? 9 : -1;
      case "searchByTerms" -> arity == 9 ? 8 : -1;
      case "listWithOffset" -> (arity == 8 || arity == 9) ? 7 : -1;
      case "listWithDeepPagination" -> arity == 8 ? 7 : -1;
      case "aggregate" -> arity == 2 ? 1 : (arity == 5 ? 4 : -1);
      case "genericAggregation" -> arity == 4 ? 3 : -1;
      case "getEntityTypeCounts" -> arity == 3 ? 2 : -1;
      case "buildDIChart" -> arity == 5 ? 4 : -1;
      default -> -1;
    };
  }

  private static boolean isLegacySubjectlessOverload(String method, int arity) {
    return switch (method) {
      case "searchByFieldWithOptions" -> arity == 9;
      case "searchByTerms" -> arity == 8;
      case "listWithOffset" -> arity == 7;
      case "listWithDeepPagination" -> arity == 7;
      case "aggregate" -> arity == 1 || arity == 4;
      case "genericAggregation" -> arity == 3;
      case "getEntityTypeCounts" -> arity == 2;
      case "buildDIChart" -> arity == 3 || arity == 4;
      default -> false;
    };
  }

  private static boolean isNonSearchPaginationReceiver(
      String method, String receiver, int callOffset, List<VarDecl> nonSearchRepoDecls) {
    boolean exempt = false;
    if ("listWithOffset".equals(method)) {
      String trimmed = receiver.trim();
      int lastDot = trimmed.lastIndexOf('.');
      String trailingId = lastDot >= 0 ? trimmed.substring(lastDot + 1).trim() : trimmed;
      boolean isSearchLike =
          trailingId.contains("search")
              || trailingId.contains("Search")
              || trimmed.contains("getSearchRepository")
              || trimmed.contains("getSearchClient");
      if (!isSearchLike) {
        VarDecl match = resolveInnermost(trailingId, callOffset, false, nonSearchRepoDecls);
        exempt =
            match != null
                || trailingId.equals("repository")
                || trailingId.equals("entityRepository")
                || trailingId.equals("timeSeriesDao")
                || trailingId.endsWith("DAO")
                || trailingId.endsWith("Dao")
                || trailingId.equals("super");
      }
    }
    return exempt;
  }

  private static boolean isNullArgument(
      String arg, int callOffset, List<VarDecl> nullSubjectDecls) {
    String trimmed = unwrapParens(arg);
    boolean isNull = LITERAL_NULL_ARG.matcher(trimmed).matches();
    if (!isNull && SIMPLE_IDENTIFIER.matcher(trimmed).matches()) {
      VarDecl match = resolveInnermost(trimmed, callOffset, false, nullSubjectDecls);
      isNull = match != null && match.flag();
    }
    return isNull;
  }

  private static String unwrapParens(String arg) {
    String trimmed = arg.trim();
    while (trimmed.startsWith("(") && trimmed.endsWith(")") && hasMatchingOuterParens(trimmed)) {
      trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
    }
    return trimmed;
  }

  private static boolean hasMatchingOuterParens(String text) {
    int depth = 0;
    boolean closesBeforeEnd = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
        if (depth == 0 && i < text.length() - 1) {
          closesBeforeEnd = true;
        }
      }
    }
    return depth == 0 && !closesBeforeEnd;
  }

  private static boolean isScopedReceiver(
      String receiver, int callOffset, List<VarDecl> declarations) {
    String trimmed = receiver.trim();
    boolean scoped = false;
    if (trimmed.endsWith(")")) {
      int open = findMatchingOpenParenBackward(trimmed, trimmed.length() - 1);
      if (open > 0) {
        String beforeParen = trimmed.substring(0, open).trim();
        scoped =
            beforeParen.endsWith(".forScope")
                || beforeParen.equals("forScope")
                || beforeParen.endsWith("new ScopedSearchClient");
      }
    } else {
      boolean thisQualified = trimmed.startsWith("this.");
      int lastDot = trimmed.lastIndexOf('.');
      String trailingId = lastDot >= 0 ? trimmed.substring(lastDot + 1).trim() : trimmed;
      VarDecl best = resolveInnermost(trailingId, callOffset, thisQualified, declarations);
      scoped = best != null && best.flag();
    }
    return scoped;
  }

  private static VarDecl resolveInnermost(
      String name, int callOffset, boolean thisQualified, List<VarDecl> declarations) {
    VarDecl best = null;
    for (VarDecl decl : declarations) {
      boolean matchesName = decl.name().equals(name);
      boolean inScope = callOffset >= decl.scopeStart() && callOffset <= decl.scopeEnd();
      boolean matchesQualifier = !thisQualified || decl.classField();
      if (matchesName && inScope && matchesQualifier) {
        if (best == null
            || (decl.scopeEnd() - decl.scopeStart()) < (best.scopeEnd() - best.scopeStart())
            || ((decl.scopeEnd() - decl.scopeStart()) == (best.scopeEnd() - best.scopeStart())
                && decl.scopeStart() > best.scopeStart())) {
          best = decl;
        }
      }
    }
    return best;
  }

  private static String extractReceiver(String source, int dotIndex) {
    int i = dotIndex - 1;
    while (i >= 0 && Character.isWhitespace(source.charAt(i))) {
      i--;
    }
    int end = i + 1;
    int parenDepth = 0;
    while (i >= 0) {
      char c = source.charAt(i);
      if (c == ')') {
        parenDepth++;
        i--;
      } else if (c == '(') {
        if (parenDepth == 0) {
          break;
        }
        parenDepth--;
        i--;
      } else if (parenDepth > 0
          || Character.isJavaIdentifierPart(c)
          || c == '.'
          || c == ' '
          || c == '\t'
          || c == '\n'
          || c == '\r') {
        if (parenDepth == 0 && Character.isWhitespace(c)) {
          int prev = skipWhitespaceBackward(source, i);
          if (prev < 0 || (source.charAt(prev) != '.' && !endsWithKeywordNew(source, prev))) {
            break;
          }
          i = prev;
        } else {
          i--;
        }
      } else {
        break;
      }
    }
    return source.substring(i + 1, end).trim();
  }

  private static int skipWhitespaceBackward(String source, int index) {
    int i = index;
    while (i >= 0 && Character.isWhitespace(source.charAt(i))) {
      i--;
    }
    return i;
  }

  private static boolean endsWithKeywordNew(String source, int endInclusive) {
    int start = endInclusive - 2;
    return start >= 0
        && source.regionMatches(start, "new", 0, 3)
        && (start == 0 || !Character.isJavaIdentifierPart(source.charAt(start - 1)));
  }

  private static int findMatchingOpenParenBackward(String text, int closeIndex) {
    int depth = 0;
    int result = -1;
    for (int i = closeIndex; i >= 0 && result < 0; i--) {
      char c = text.charAt(i);
      if (c == ')') {
        depth++;
      } else if (c == '(') {
        depth--;
        if (depth == 0) {
          result = i;
        }
      }
    }
    return result;
  }

  private static List<String> parseArguments(String source, int openParenIndex) {
    List<String> args = new ArrayList<>();
    int parenDepth = 1;
    int braceDepth = 0;
    int bracketDepth = 0;
    int argStart = openParenIndex + 1;
    boolean closed = false;

    for (int i = openParenIndex + 1; i < source.length() && !closed; i++) {
      char c = source.charAt(i);
      if (c == '(') {
        parenDepth++;
      } else if (c == ')') {
        parenDepth--;
        if (parenDepth == 0) {
          String last = source.substring(argStart, i).trim();
          if (!last.isEmpty() || !args.isEmpty()) {
            args.add(last);
          }
          closed = true;
        }
      } else if (c == '{') {
        braceDepth++;
      } else if (c == '}') {
        braceDepth--;
      } else if (c == '[') {
        bracketDepth++;
      } else if (c == ']') {
        bracketDepth--;
      } else if (c == ',' && parenDepth == 1 && braceDepth == 0 && bracketDepth == 0) {
        args.add(source.substring(argStart, i).trim());
        argStart = i + 1;
      }
    }
    return closed ? args : null;
  }

  private static String stripCommentsAndLiterals(String source) {
    StringBuilder out = new StringBuilder(source.length());
    int len = source.length();
    int i = 0;
    while (i < len) {
      char c = source.charAt(i);
      if (c == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
        out.append("  ");
        i += 2;
        while (i < len && source.charAt(i) != '\n') {
          out.append(' ');
          i++;
        }
      } else if (c == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
        out.append("  ");
        i += 2;
        while (i < len
            && !(source.charAt(i) == '*' && i + 1 < len && source.charAt(i + 1) == '/')) {
          out.append(source.charAt(i) == '\n' ? '\n' : ' ');
          i++;
        }
        if (i + 1 < len) {
          out.append("  ");
          i += 2;
        }
      } else if (c == '"'
          && i + 2 < len
          && source.charAt(i + 1) == '"'
          && source.charAt(i + 2) == '"') {
        out.append("\"\"\"");
        i += 3;
        while (i < len
            && !(source.charAt(i) == '"'
                && i + 2 < len
                && source.charAt(i + 1) == '"'
                && source.charAt(i + 2) == '"')) {
          out.append(source.charAt(i) == '\n' ? '\n' : ' ');
          i++;
        }
        if (i + 2 < len) {
          out.append("\"\"\"");
          i += 3;
        }
      } else if (c == '"' || c == '\'') {
        char quote = c;
        out.append(quote);
        i++;
        while (i < len && source.charAt(i) != quote) {
          if (source.charAt(i) == '\\' && i + 1 < len) {
            out.append("  ");
            i += 2;
          } else {
            out.append(' ');
            i++;
          }
        }
        if (i < len) {
          out.append(quote);
          i++;
        }
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }
}
