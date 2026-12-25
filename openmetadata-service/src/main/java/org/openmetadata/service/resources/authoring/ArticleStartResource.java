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
package org.openmetadata.service.resources.authoring;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.io.InputStream;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.openmetadata.schema.api.data.ArticleDraft;
import org.openmetadata.schema.api.data.DescribeArticle;
import org.openmetadata.schema.api.data.ImportedArticle;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.authoring.ArticleSources;
import org.openmetadata.service.authoring.ArticleWriter;
import org.openmetadata.service.authoring.WordDocument;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;

@Path("/v1/articleStarts")
@Tag(
    name = "Article Starts",
    description = "Text to start an article from. Nothing is stored until the article is created.")
@Produces(MediaType.APPLICATION_JSON)
@Collection(name = "articleStarts")
public class ArticleStartResource {
  private final Authorizer authorizer;
  private final ArticleSources sources;

  public ArticleStartResource(Authorizer authorizer) {
    this.authorizer = authorizer;
    this.sources = new ArticleSources(new ViewPermissionFilter(authorizer));
  }

  @POST
  @Path("/agentDraft")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "draftArticle",
      summary = "Ask an agent for a first draft",
      description =
          "The agent draws on the tables, approved metrics and approved glossary terms the caller"
              + " may view. Unavailable while no AI model is configured.")
  public ArticleDraft draft(
      @Context SecurityContext securityContext, @Valid @NotNull DescribeArticle request) {
    requireAuthor(securityContext);
    ArticleWriter writer = ArticleWriter.configured();
    String brief = request.getBrief();
    return writer.write(brief, sources.about(brief, securityContext));
  }

  @POST
  @Path("/wordDocument")
  @Consumes(MediaType.MULTIPART_FORM_DATA)
  @Operation(
      operationId = "readWordDocument",
      summary = "Read a Word document as an article",
      description = "Keeps headings, lists, tables, links and emphasis, and leaves pictures out.")
  public ImportedArticle readWordDocument(
      @Context SecurityContext securityContext, @NotNull @FormDataParam("file") InputStream file)
      throws IOException {
    requireAuthor(securityContext);
    return WordDocument.read(file);
  }

  private void requireAuthor(SecurityContext securityContext) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.PAGE, MetadataOperation.CREATE),
        new CreateResourceContext<>(Entity.PAGE, new Page()));
  }
}
