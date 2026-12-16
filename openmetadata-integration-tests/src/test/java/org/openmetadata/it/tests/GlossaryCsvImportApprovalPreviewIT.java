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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.listTasks;
import static org.openmetadata.it.tests.ChangeRequestITSupport.openTaskFilters;
import static org.openmetadata.it.tests.ChangeRequestITSupport.taskPayloadJson;

import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * A glossary CSV import that changes a term's reviewers opens an approval task that previews the
 * change. The stored import version keeps the change description the import records.
 */
@ExtendWith(TestNamespaceExtension.class)
class GlossaryCsvImportApprovalPreviewIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(2);

  @Test
  void aReviewerChangeImportedFromCsvIsPreviewedOnTheApprovalTask(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    var shared = SharedEntities.get();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("csvpreview"))
                        .withDescription("Glossary for the CSV import preview test")));
    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("imported_reviewers")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term whose reviewers an import replaces")
                    .withReviewers(List.of(shared.USER1_REF)));
    Task opened = awaitOpenTask(term, "");

    String exported = admin.glossaries().exportCsv(glossary.getName());
    String imported =
        exported.replace("user:" + shared.USER1.getName(), "user:" + shared.USER2.getName());
    CsvImportResult result =
        JsonUtils.readValue(
            admin.glossaries().importCsv(glossary.getName(), imported, false),
            CsvImportResult.class);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), JsonUtils.pojoToJson(result));

    Task superseding = awaitOpenTask(term, shared.USER2.getName());
    assertTrue(!superseding.getId().equals(opened.getId()), "the import supersedes the task");
    assertTrue(
        taskPayloadJson(superseding.getId()).contains("reviewers"),
        taskPayloadJson(superseding.getId()));

    GlossaryTerm stored = admin.glossaryTerms().get(term.getId().toString());
    ChangeDescription change =
        admin
            .glossaryTerms()
            .getVersion(term.getId().toString(), stored.getVersion())
            .getChangeDescription();
    // The stored import version names what the row changed, as an API edit's version does.
    assertTrue(namesField(change.getFieldsAdded(), "reviewers"), JsonUtils.pojoToJson(change));
    assertTrue(namesField(change.getFieldsDeleted(), "reviewers"), JsonUtils.pojoToJson(change));
    assertFalse(namesField(change.getFieldsUpdated(), "displayName"), JsonUtils.pojoToJson(change));
  }

  private static Task awaitOpenTask(GlossaryTerm term, String previewing) {
    Awaitility.await(
            "open approval task for %s previewing %s".formatted(term.getName(), previewing))
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> openTask(term, previewing) != null);
    return openTask(term, previewing);
  }

  private static Task openTask(GlossaryTerm term, String previewing) {
    return listTasks(openTaskFilters(term.getFullyQualifiedName())).stream()
        .filter(task -> taskPayloadJson(task.getId()).contains(previewing))
        .findFirst()
        .orElse(null);
  }

  private static boolean namesField(List<FieldChange> changes, String field) {
    return changes != null && changes.stream().anyMatch(change -> field.equals(change.getName()));
  }
}
