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

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.ArticleDraft;
import org.openmetadata.service.llm.CompletionOptions;
import org.openmetadata.service.llm.CompletionResult;
import org.openmetadata.service.llm.LLMCompletionClient;

class ArticleWriterTest {
  private static final String BRIEF = " How refunds work ";

  record Titled(String answer, String title) {}

  static Stream<Titled> answers() {
    return Stream.of(
        new Titled("[{\"title\": \" Refunds \", \"markdown\": \"Text\"}]", "Refunds"),
        new Titled("[{\"title\": \"   \", \"markdown\": \"Text\"}]", "How refunds work"),
        new Titled("[{\"markdown\": \"Text\"}]", "How refunds work"));
  }

  @ParameterizedTest
  @MethodSource("answers")
  void aDraftWithoutATitleIsNamedAfterItsBrief(Titled titled) {
    ArticleWriter writer = new ArticleWriter(new ScriptedModel(titled.answer()));

    ArticleDraft draft = writer.write(BRIEF, List.of());

    assertEquals(titled.title(), draft.getTitle());
  }

  private static final class ScriptedModel extends LLMCompletionClient {
    private final String answer;

    ScriptedModel(String answer) {
      super(1);
      this.answer = answer;
    }

    @Override
    protected CompletionResult doComplete(
        String systemPrompt, String userPrompt, CompletionOptions options) {
      return new CompletionResult(answer, 0, 0);
    }

    @Override
    public String getModelId() {
      return "scripted";
    }
  }
}
