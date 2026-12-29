package org.openmetadata.service.authoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.type.EntityReference;

class ArticleMarkdownServiceTest {
  private static final ArticleMarkdownService MARKDOWN = new ArticleMarkdownService(null);

  @ParameterizedTest
  @ValueSource(strings = {"No", "null", "TRUE", "2024", "1.5", "Rules: new", "- a"})
  void aTitleYamlWouldReadAsSomethingElseIsQuoted(String title) {
    assertThat(written(title, "marts.refunds")).contains("\ntitle: \"" + title + "\"\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {"Refund rules", "Notes (2024)", "Nothing else", "R&D / sales"})
  void aTitleThatReadsAsItselfIsNot(String title) {
    assertThat(written(title, "marts.refunds")).contains("\ntitle: " + title + "\n");
  }

  @Test
  void anAssetWithACommaInItsNameStaysOneAsset() {
    assertThat(written("Refunds", "bi.Sales, EMEA")).contains("\nassets: [\"bi.Sales, EMEA\"]\n");
  }

  private static String written(String title, String asset) {
    Page article =
        new Page()
            .withName("article")
            .withDisplayName(title)
            .withVersion(0.1)
            .withDescription("Text.")
            .withRelatedEntities(
                List.of(new EntityReference().withType("table").withFullyQualifiedName(asset)));
    return MARKDOWN.write(null, article);
  }
}
