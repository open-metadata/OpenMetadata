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
package org.openmetadata.it.catalog.drives;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ImportedArticle;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;

/** A Word file is previewed from its stored content, by whoever may see the file. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class ContextFileWordPreviewIT {
  private static final String FILES = "v1/contextCenter/drive/files/";
  private static final String PRIVATE =
      "[{\"op\":\"add\",\"path\":\"/shareConfig\",\"value\":{\"visibility\":\"Private\"}}]";
  private static final String READER = "test@open-metadata.org";
  private static final int OK = 200;
  private static final int BAD_REQUEST = 400;
  private static final int FORBIDDEN = 403;

  @Test
  void aWordFileIsReadUntilItIsPrivate(TestNamespace ns) throws IOException {
    ContextFile file = upload(ns.prefix("refunds") + ".docx", wordDocument());
    RestClient reader = RestClient.forUser(READER, new String[] {});

    try (Response preview = preview(file, reader)) {
      String body = preview.readEntity(String.class);
      assertEquals(OK, preview.getStatus(), body);
      assertEquals(
          "<p>Refunds take five days.</p>",
          JsonUtils.readValue(body, ImportedArticle.class).getContent());
    }

    makePrivate(file);

    try (Response preview = preview(file, reader)) {
      assertEquals(FORBIDDEN, preview.getStatus());
    }
  }

  @Test
  void aFileThatIsNotAWordDocumentIsRefused(TestNamespace ns) throws IOException {
    ContextFile file =
        upload(ns.prefix("notes") + ".docx", "Only text".getBytes(StandardCharsets.UTF_8));

    try (Response preview = preview(file, RestClient.admin())) {
      assertEquals(BAD_REQUEST, preview.getStatus());
    }
  }

  private static ContextFile upload(String name, byte[] content) throws IOException {
    try (FormDataMultiPart form = new FormDataMultiPart()) {
      form.bodyPart(
          new StreamDataBodyPart(
              "file",
              new ByteArrayInputStream(content),
              name,
              MediaType.APPLICATION_OCTET_STREAM_TYPE));
      try (Response response = asAdmin("upload").post(Entity.entity(form, form.getMediaType()))) {
        String body = response.readEntity(String.class);
        assertEquals(Response.Status.Family.SUCCESSFUL, response.getStatusInfo().getFamily(), body);
        return JsonUtils.readValue(body, ContextFile.class);
      }
    }
  }

  private static void makePrivate(ContextFile file) {
    try (Response response =
        asAdmin(file.getId().toString())
            .method("PATCH", Entity.entity(PRIVATE, MediaType.APPLICATION_JSON_PATCH_JSON))) {
      assertEquals(OK, response.getStatus(), response.readEntity(String.class));
    }
  }

  private static Response preview(ContextFile file, RestClient rest) {
    return rest.rawGet(FILES + file.getId() + "/wordDocument");
  }

  private static Invocation.Builder asAdmin(String path) {
    return RestClient.admin()
        .webTarget(FILES + path)
        .register(MultiPartFeature.class)
        .request(MediaType.APPLICATION_JSON)
        .header("Authorization", "Bearer " + SdkClients.getAdminToken());
  }

  private static byte[] wordDocument() throws IOException {
    try (XWPFDocument document = new XWPFDocument();
        ByteArrayOutputStream file = new ByteArrayOutputStream()) {
      document.createParagraph().createRun().setText("Refunds take five days.");
      document.write(file);
      return file.toByteArray();
    }
  }
}
