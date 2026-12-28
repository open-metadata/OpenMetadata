package org.openmetadata.service.alerting.content.template.sandbox;

import com.github.jknack.handlebars.internal.HbsLexer;
import com.github.jknack.handlebars.internal.antlr.CharStreams;
import com.github.jknack.handlebars.internal.antlr.Token;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the constructs a template may not use, from the tokens of the Handlebars lexer itself, so
 * the check reads a template exactly as the engine will.
 */
final class TemplateConstructScanner {

  private static final Map<Integer, String> UNSUPPORTED_TOKENS =
      Map.of(
          HbsLexer.DECORATOR, "Decorators",
          HbsLexer.START_SET_DELIMITER, "Custom delimiters",
          HbsLexer.START_RAW_BLOCK, "Raw blocks",
          HbsLexer.START_LT, "Parent templates",
          HbsLexer.START_DOLLAR, "Inheritance blocks");

  private static final Set<Integer> TAG_OPENERS =
      Set.of(HbsLexer.START, HbsLexer.START_RAW, HbsLexer.LP);

  private static final Set<Integer> WHITESPACE_CONTROL = Set.of(HbsLexer.WS_CONTROL);

  private static final Set<Integer> TAG_MODIFIERS =
      Set.of(HbsLexer.HASH, HbsLexer.CARET, HbsLexer.AMP, HbsLexer.ELSE);

  private static final Set<Integer> TAG_CLOSERS =
      Set.of(HbsLexer.END, HbsLexer.END_RAW, HbsLexer.RP, HbsLexer.WS_CONTROL);

  private final Set<String> helperNames;

  TemplateConstructScanner(Set<String> helperNames) {
    this.helperNames = helperNames;
  }

  void requireSupported(String template) {
    List<? extends Token> tokens = tokensOf(template);
    for (int index = 0; index < tokens.size(); index++) {
      requireSupportedToken(tokens, index);
      requireAvailableHelper(tokens, index);
    }
  }

  private static List<? extends Token> tokensOf(String template) {
    HbsLexer lexer = new HbsLexer(CharStreams.fromString(template), "{{", "}}");
    lexer.removeErrorListeners();
    return lexer.getAllTokens();
  }

  private static void requireSupportedToken(List<? extends Token> tokens, int index) {
    String construct = unsupportedConstruct(tokens, index);
    if (construct != null) {
      throw refused("%s are not supported in notification templates", construct, tokens.get(index));
    }
  }

  // The lexer reads '>' as its own token only where it opens a partial: {{> name}} is START GT and
  // {{#> name}} is START HASH GT.
  private static String unsupportedConstruct(List<? extends Token> tokens, int index) {
    int type = tokens.get(index).getType();
    String construct = UNSUPPORTED_TOKENS.get(type);
    if (type == HbsLexer.GT) {
      construct = hasType(tokens, index - 1, HbsLexer.HASH) ? "Partial blocks" : "Partials";
    }
    return construct;
  }

  // A tag whose name is followed by arguments, and every sub-expression, calls a helper; a name
  // standing alone may also be a data path, which is always allowed.
  private void requireAvailableHelper(List<? extends Token> tokens, int index) {
    int nameIndex = helperNameIndex(tokens, index);
    boolean isCall = nameIndex > 0 && isHelperCall(tokens, index, nameIndex);
    if (isCall && !helperNames.contains(tokens.get(nameIndex).getText())) {
      throw refused(
          "Helper '%s' is not available in notification templates",
          tokens.get(nameIndex).getText(), tokens.get(nameIndex));
    }
  }

  // A tag reads START, an optional '~', at most one of '#', '^', '&' or 'else', then the name.
  private static int helperNameIndex(List<? extends Token> tokens, int index) {
    boolean opensCall = TAG_OPENERS.contains(tokens.get(index).getType());
    int nameIndex = skipOne(tokens, skipOne(tokens, index + 1, WHITESPACE_CONTROL), TAG_MODIFIERS);
    return opensCall && hasType(tokens, nameIndex, HbsLexer.QID) ? nameIndex : -1;
  }

  private static int skipOne(List<? extends Token> tokens, int index, Set<Integer> types) {
    boolean skips = index < tokens.size() && types.contains(tokens.get(index).getType());
    return skips ? index + 1 : index;
  }

  private static boolean isHelperCall(List<? extends Token> tokens, int index, int nameIndex) {
    boolean isSubExpression = tokens.get(index).getType() == HbsLexer.LP;
    int next = nameIndex + 1;
    boolean hasArguments =
        next < tokens.size() && !TAG_CLOSERS.contains(tokens.get(next).getType());
    return isSubExpression || hasArguments;
  }

  private static boolean hasType(List<? extends Token> tokens, int index, int type) {
    return index >= 0 && index < tokens.size() && tokens.get(index).getType() == type;
  }

  private static TemplateRefusedException refused(String format, String subject, Token token) {
    return new TemplateRefusedException(
        String.format(format, subject) + String.format(" (line %d)", token.getLine()));
  }
}
