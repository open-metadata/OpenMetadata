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
package org.openmetadata.it.governance.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ImportedArticle;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;

/** People who may create articles start one from a Word document. */
@ExtendWith(TestNamespaceExtension.class)
class KnowledgePageWordImportIT {
  private static final String IMPORT = "v1/articleStarts/wordDocument";
  private static final int OK = 200;
  private static final int FORBIDDEN = 403;

  @Test
  void aWordDocumentComesBackAsTheTextOfAnArticle() throws IOException {
    try (Response response = upload(SdkClients.getAdminToken())) {
      String body = response.readEntity(String.class);

      assertEquals(OK, response.getStatus(), body);
      assertEquals(
          "<p>Refunds take five days.</p>",
          JsonUtils.readValue(body, ImportedArticle.class).getContent());
    }
  }

  @Test
  void whoeverMayNotCreateArticlesIsRefused(TestNamespace ns) throws IOException {
    String token =
        RestrictedCallers.of(
                DenyPolicyPrincipals.userDeniedWhen(
                    ns.shortPrefix("reader"), "page", MetadataOperation.CREATE, "true", ns))
            .token();

    try (Response response = upload(token)) {
      assertEquals(FORBIDDEN, response.getStatus());
    }
  }

  private static Response upload(String token) throws IOException {
    try (FormDataMultiPart form = new FormDataMultiPart()) {
      form.bodyPart(
          new StreamDataBodyPart(
              "file",
              new ByteArrayInputStream(wordDocument()),
              "refunds.docx",
              MediaType.APPLICATION_OCTET_STREAM_TYPE));
      return RestClient.admin()
          .webTarget(IMPORT)
          .register(MultiPartFeature.class)
          .request(MediaType.APPLICATION_JSON)
          .header("Authorization", "Bearer " + token)
          .post(Entity.entity(form, form.getMediaType()));
    }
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
