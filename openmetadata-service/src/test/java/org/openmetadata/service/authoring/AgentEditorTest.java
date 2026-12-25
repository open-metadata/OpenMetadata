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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.feed.InlineReviewAnchor;
import org.openmetadata.service.llm.CompletionOptions;
import org.openmetadata.service.llm.CompletionResult;
import org.openmetadata.service.llm.LLMCompletionClient;
import org.openmetadata.service.llm.LLMCompletionException;

class AgentEditorTest {
  private static final String REQUEST = "Make it shorter";
  private static final InlineReviewAnchor PASSAGE =
      new InlineReviewAnchor()
          .withQuote("take five days")
          .withPrefix("Refunds ")
          .withSuffix(" at most.");

  @Test
  void theModelsWordsAndReasonBecomeTheEdit() {
    ScriptedModel model =
        new ScriptedModel("[{\"replacement\": \"take 5 days\", \"reason\": \"Shorter.\"}]");

    AgentEditor.Edit edit = new AgentEditor(model).edit(REQUEST, PASSAGE, "<p>Refunds</p>");

    assertEquals(new AgentEditor.Edit("take 5 days", "Shorter."), edit);
  }

  @Test
  void theRequestIsTheReasonWhenTheModelGivesNone() {
    ScriptedModel model = new ScriptedModel("[{\"replacement\": \"\"}]");

    AgentEditor.Edit edit = new AgentEditor(model).edit(REQUEST, PASSAGE, "<p>Refunds</p>");

    assertEquals(new AgentEditor.Edit("", REQUEST), edit);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[]",
        "[{\"reason\": \"It is fine\"}]",
        "[{\"replacement\": \"take five days\", \"reason\": \"It is fine\"}]"
      })
  void anAnswerThatChangesNothingIsRefused(String answer) {
    AgentEditor editor = new AgentEditor(new ScriptedModel(answer));

    assertThrows(
        LLMCompletionException.class, () -> editor.edit(REQUEST, PASSAGE, "<p>Refunds</p>"));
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
