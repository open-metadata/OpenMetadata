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
package org.openmetadata.it.tests.attachments;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.attachments.AssetType;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * An image uploaded into an entity description (#40355) through the real HTTP API, stored in the
 * suite's object storage and read back. The storage-disabled branches are in
 * AttachmentResourceTest: this suite always runs with object storage on.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class AttachmentResourceIT {
  private static final HttpClient HTTP =
      HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
  // A 1x1 PNG.
  private static final byte[] PNG =
      Base64.getDecoder()
          .decode(
              "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
  private static final long TOKEN_TTL_SECONDS = 3600;

  @Test
  void descriptionImageIsStoredAndDownloadsWithItsBytes(TestNamespace ns) throws Exception {
    String link = descriptionLink(ns);

    HttpResponse<String> upload = upload(SdkClients.getAdminToken(), link);

    assertEquals(201, upload.statusCode(), upload.body());
    Asset asset = JsonUtils.readValue(upload.body(), Asset.class);
    assertEquals(link, asset.getEntityLink());
    assertEquals(AssetType.Inline, asset.getAssetType());
    HttpResponse<byte[]> download = download(asset.getId());
    assertEquals(200, download.statusCode());
    assertArrayEquals(PNG, download.body());
  }

  @Test
  void uploadIsForbiddenWithoutEditDescription(TestNamespace ns) throws Exception {
    String link = descriptionLink(ns);
    User denied =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("attach"),
            Entity.GLOSSARY_TERM,
            MetadataOperation.EDIT_DESCRIPTION,
            null);
    String token =
        JwtAuthProvider.tokenFor(
            denied.getName(), denied.getEmail(), new String[] {}, TOKEN_TTL_SECONDS);

    HttpResponse<String> upload = upload(token, link);

    assertEquals(403, upload.statusCode(), upload.body());
  }

  private static String descriptionLink(TestNamespace ns) {
    GlossaryTerm term =
        GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));
    return "<#E::glossaryTerm::" + term.getFullyQualifiedName() + "::description>";
  }

  private static HttpResponse<String> upload(String token, String entityLink) throws Exception {
    String boundary = "----om" + UUID.randomUUID();
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    write(body, part(boundary, "entityLink") + entityLink + "\r\n");
    write(body, part(boundary, "assetType") + AssetType.Inline.value() + "\r\n");
    write(
        body,
        "--"
            + boundary
            + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"diagram.png\""
            + "\r\nContent-Type: image/png\r\n\r\n");
    body.write(PNG);
    write(body, "\r\n--" + boundary + "--\r\n");
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + "/v1/attachments/upload"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build();
    return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<byte[]> download(String assetId) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create(SdkClients.getServerUrl() + "/v1/attachments/" + assetId + "/download"))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .GET()
            .build();
    return HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
  }

  private static String part(String boundary, String name) {
    return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n";
  }

  private static void write(ByteArrayOutputStream out, String text) {
    out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
  }
}
