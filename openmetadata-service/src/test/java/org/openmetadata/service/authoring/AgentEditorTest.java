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

package org.openmetadata.service.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.feed.CreateInlineReview;
import org.openmetadata.schema.entity.feed.InlineReviewAnchor;
import org.openmetadata.schema.entity.feed.InlineReviewKind;
import org.openmetadata.service.llm.CompletionOptions;
import org.openmetadata.service.llm.CompletionResult;
import org.openmetadata.service.llm.LLMCompletionClient;

class AgentEditorTest {
  private static final String REQUEST = "Make it shorter";
  private static final String ARTICLE =
      "<h2>Scope</h2>\n<p>Refunds take <strong>five</strong> days<br>at most.</p>"
          + "<ul><li><p>Paid by card.</p></li></ul>";
  private static final InlineReviewAnchor PASSAGE =
      new InlineReviewAnchor()
          .withQuote("take five days")
          .withPrefix("Refunds ")
          .withSuffix(" at most.");

  @Test
  void theModelsWordsAndReasonBecomeTheEdit() {
    ScriptedModel model =
        new ScriptedModel("[{\"replacement\": \"take 5 days\", \"reason\": \"Shorter.\"}]");

    CreateInlineReview answer = new AgentEditor(model).edit(REQUEST, PASSAGE, "<p>Refunds</p>");

    assertEquals(changeTo("take 5 days").withMessage("Shorter."), answer);
  }

  @Test
  void theRequestIsTheReasonWhenTheModelGivesNone() {
    ScriptedModel model = new ScriptedModel("[{\"replacement\": \"\"}]");

    CreateInlineReview answer = new AgentEditor(model).edit(REQUEST, PASSAGE, "<p>Refunds</p>");

    assertEquals(changeTo("").withMessage(REQUEST), answer);
  }

  record Unchanged(String answer, String message) {}

  static Stream<Unchanged> answersThatChangeNothing() {
    return Stream.of(
        new Unchanged("[]", "I have no better words for this."),
        new Unchanged("[null]", "I have no better words for this."),
        new Unchanged("[{\"reason\": \"It is fine\"}]", "It is fine"),
        new Unchanged(
            "[{\"replacement\": \"take five days\", \"reason\": \"It is fine\"}]", "It is fine"));
  }

  @ParameterizedTest
  @MethodSource("answersThatChangeNothing")
  void anAnswerThatChangesNothingIsACommentOnTheSameWords(Unchanged unchanged) {
    AgentEditor editor = new AgentEditor(new ScriptedModel(unchanged.answer()));

    CreateInlineReview answer = editor.edit(REQUEST, PASSAGE, "<p>Refunds</p>");

    assertEquals(comment(PASSAGE, unchanged.message()), answer);
  }

  @Test
  void theModelReadsTheArticleAsMarkdownWithoutTheNamesOfCatalogItems() {
    ScriptedModel model = new ScriptedModel("[{\"replacement\": \"x\"}]");
    String html =
        "<h2>Scope</h2><div data-type=\"catalog-item\" data-kind=\"table\""
            + " data-id=\"b2f7c1de-0000-4000-8000-000000000001\">Secret payroll</div>";

    new AgentEditor(model).edit(REQUEST, PASSAGE, html);

    assertTrue(model.asked.contains("## Scope"), model.asked);
    assertFalse(model.asked.contains("Secret payroll"), model.asked);
  }

  @Test
  void theModelReadsAnArticleStoredAsMarkdownAsItIs() {
    ScriptedModel model = new ScriptedModel("[{\"replacement\": \"x\"}]");

    new AgentEditor(model).edit(REQUEST, PASSAGE, "## Scope\n\n- a < b");

    assertTrue(model.asked.contains("## Scope\\n\\n- a < b"), model.asked);
  }

  @Test
  void aRemarkOnWordsIsPlacedWhereTheEditorPutsThem() {
    List<CreateInlineReview> reviews =
        review(
            "[{\"quote\": \"five days\", \"replacement\": \"5 days\", \"reason\": \"Shorter.\"},"
                + "{\"quote\": \"Scope\", \"reason\": \"Which one?\"}]");

    assertEquals(
        List.of(
            suggestion(
                    "\nScope\nRefunds take ",
                    "five days",
                    "\uFFFCat most.\nPaid by card.",
                    "5 days")
                .withMessage("Shorter."),
            comment(
                new InlineReviewAnchor()
                    .withQuote("Scope")
                    .withPrefix("\n")
                    .withSuffix("\nRefunds take five days\uFFFCat most.\nPaid by"),
                "Which one?")),
        reviews);
  }

  @ParameterizedTest
  @ValueSource(strings = {"ten days", "Refunds take five days at most", "a", ""})
  void aRemarkThatHasNoCertainPlaceIsAboutTheWholeArticle(String quote) {
    List<CreateInlineReview> reviews =
        review(
            "[{\"quote\": \"" + quote + "\", \"replacement\": \"x\", \"reason\": \"Unclear.\"}]");

    assertEquals(List.of(comment(new InlineReviewAnchor().withQuote(""), "Unclear.")), reviews);
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "[{\"quote\": \"Scope\"}]"})
  void theAgentSaysSoWhenItHasNothingToSay(String answer) {
    List<CreateInlineReview> reviews = review(answer);

    assertEquals(
        List.of(
            comment(
                new InlineReviewAnchor().withQuote(""),
                "I read the whole article and found nothing to change.")),
        reviews);
  }

  @Test
  void onlyTheFirstTenRemarksAreKept() {
    String answer =
        IntStream.rangeClosed(1, 12)
            .mapToObj(number -> "{\"quote\": \"\", \"reason\": \"Remark " + number + "\"}")
            .collect(Collectors.joining(",", "[", "]"));

    List<CreateInlineReview> reviews = review(answer);

    assertEquals(10, reviews.size());
    assertEquals("Remark 10", reviews.getLast().getMessage());
  }

  private static List<CreateInlineReview> review(String answer) {
    return new AgentEditor(new ScriptedModel(answer)).review(REQUEST, ARTICLE);
  }

  private static CreateInlineReview changeTo(String replacement) {
    return suggestion(PASSAGE.getPrefix(), PASSAGE.getQuote(), PASSAGE.getSuffix(), replacement);
  }

  private static CreateInlineReview suggestion(
      String prefix, String quote, String suffix, String replacement) {
    return new CreateInlineReview()
        .withKind(InlineReviewKind.SUGGESTION)
        .withAnchor(new InlineReviewAnchor().withQuote(quote).withPrefix(prefix).withSuffix(suffix))
        .withReplacement(replacement);
  }

  private static CreateInlineReview comment(InlineReviewAnchor anchor, String message) {
    return new CreateInlineReview()
        .withKind(InlineReviewKind.COMMENT)
        .withAnchor(anchor)
        .withMessage(message);
  }

  private static final class ScriptedModel extends LLMCompletionClient {
    private final String answer;
    private String asked;

    ScriptedModel(String answer) {
      super(1);
      this.answer = answer;
    }

    @Override
    protected CompletionResult doComplete(
        String systemPrompt, String userPrompt, CompletionOptions options) {
      asked = userPrompt;
      return new CompletionResult(answer, 0, 0);
    }

    @Override
    public String getModelId() {
      return "scripted";
    }
  }
}
