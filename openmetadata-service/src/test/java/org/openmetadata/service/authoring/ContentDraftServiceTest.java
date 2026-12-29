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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.ContentDraftDAO.DraftRow;

class ContentDraftServiceTest {
  private static final UUID ARTICLE = UUID.randomUUID();
  private static final String STARTED_FROM = "the text before";

  // No request can be timed to save between a publish and the clean-up after it.
  @Test
  void textTypedWhilePublishingIsADraftOfTheTextAsItWasStored() {
    CollectionDAO database = mock(CollectionDAO.class, RETURNS_DEEP_STUBS);
    ContentDraft published = draft("first", "<p onclick=\"pay()\">Paid</p>");
    ContentDraft typedMeanwhile = draft("second", "<p>Paid at once</p>");
    when(database.contentDraftDAO().find(ARTICLE.toString()))
        .thenReturn(JsonUtils.pojoToJson(typedMeanwhile));
    when(database.inlineReviewDAO().findOnDraft(anyString())).thenReturn(List.of());

    new ContentDraftService(database, Clock.systemUTC())
        .settle(database, mock(AuthoredEntity.class), published, "<p>Paid</p>");

    ArgumentCaptor<DraftRow> kept = ArgumentCaptor.forClass(DraftRow.class);
    verify(database.contentDraftDAO()).update(kept.capture());
    ContentDraft draft = JsonUtils.readValue(kept.getValue().json(), ContentDraft.class);
    assertEquals("<p>Paid at once</p>", draft.getContent());
    assertEquals(DigestUtils.sha256Hex("<p>Paid</p>"), draft.getBase());
  }

  private static ContentDraft draft(String revision, String content) {
    return new ContentDraft()
        .withEntityId(ARTICLE)
        .withContent(content)
        .withRevision(revision)
        .withBase(STARTED_FROM);
  }
}
