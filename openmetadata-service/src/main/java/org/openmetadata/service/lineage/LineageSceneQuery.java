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

package org.openmetadata.service.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.lineage.LineageSceneSearch.DOMAINS_FQN_FIELD;
import static org.openmetadata.service.lineage.LineageSceneSearch.UPSTREAM_LINEAGE_DOC_ID_FIELD;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import es.co.elastic.clients.elasticsearch._types.FieldValue;
import es.co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.util.MissingRequiredPropertyException;
import jakarta.json.JsonException;
import jakarta.json.stream.JsonGenerator;
import jakarta.ws.rs.BadRequestException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.search.lineage.LineageDomainFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import os.org.opensearch.client.opensearch._types.OpenSearchException;

/** Builds the shared Elasticsearch/OpenSearch query DSL at the search boundary. */
final class LineageSceneQuery {
  private static final JacksonJsonpMapper JSON_MAPPER = new JacksonJsonpMapper();
  private static final String INVALID_QUERY_FILTER =
      "Invalid query_filter: expected an Elasticsearch query object";
  private static final int BAD_REQUEST = 400;
  private static final String QUERY_SHARD_EXCEPTION = "query_shard_exception";
  private static final String FAILED_TO_PARSE_QUERY = "Failed to parse query";

  private LineageSceneQuery() {}

  static Query parseQueryFilter(String queryFilter) {
    Query result = null;
    if (!nullOrEmpty(queryFilter)) {
      try {
        JsonNode filter = JsonUtils.readTree(queryFilter);
        JsonNode innerQuery = filter.has("query") ? filter.path("query") : filter;
        if (!nullOrEmpty(innerQuery)) {
          result = Query.of(clause -> clause.withJson(new StringReader(innerQuery.toString())));
        }
      } catch (JsonParsingException | JsonException | MissingRequiredPropertyException e) {
        throw invalidQueryFilter(e);
      }
    }
    return result;
  }

  // The client accepts unknown clauses and empty values, so a filter can parse and still be
  // rejected by the search engine; that rejection is the caller's error, not a server error.
  static boolean isRejectedBySearchEngine(Throwable error) {
    boolean rejected = false;
    for (Throwable cause = error; cause != null && !rejected; cause = cause.getCause()) {
      rejected = isBadRequest(cause);
    }
    return rejected;
  }

  private static boolean isBadRequest(Throwable error) {
    return error instanceof ElasticsearchException elasticError
            && elasticError.status() == BAD_REQUEST
        || error instanceof OpenSearchException openSearchError
            && openSearchError.status() == BAD_REQUEST
        || error instanceof SearchException searchError && isSearchBadRequest(searchError);
  }

  // On multi-index aliases like dataAsset, empty shards short-circuit while populated shards fail
  // with query_shard_exception; SearchShardFailures raises a 500 SearchException carrying the
  // shard parse error. Classify those parse errors as bad query_filter without masking mapping or
  // cluster failures.
  private static boolean isSearchBadRequest(SearchException error) {
    boolean badStatus =
        error.getResponse() != null && error.getResponse().getStatus() == BAD_REQUEST;
    String message = error.getMessage();
    boolean shardQueryParseError =
        message != null
            && message.contains(QUERY_SHARD_EXCEPTION)
            && message.contains(FAILED_TO_PARSE_QUERY);
    return badStatus || shardQueryParseError;
  }

  static BadRequestException invalidQueryFilter(Throwable cause) {
    return new BadRequestException(INVALID_QUERY_FILTER, cause);
  }

  static String rootAssetQuery(LineageSceneRequest request) {
    BoolQuery.Builder query =
        new BoolQuery.Builder()
            .must(
                clause ->
                    clause.term(term -> term.field("deleted").value(request.includeDeleted())));
    return scopedQuery(query, request);
  }

  static String rootLineageParticipantQuery(LineageSceneRequest request) {
    BoolQuery.Builder query =
        new BoolQuery.Builder()
            .must(clause -> clause.exists(exists -> exists.field(UPSTREAM_LINEAGE_DOC_ID_FIELD)));
    return scopedQuery(query, request);
  }

  static String parentFieldQuery(String fieldName, String fieldValue, LineageSceneRequest request) {
    BoolQuery.Builder query =
        new BoolQuery.Builder()
            .must(
                clause -> clause.wildcard(wildcard -> wildcard.field(fieldName).value(fieldValue)))
            .must(
                clause ->
                    clause.term(term -> term.field("deleted").value(request.includeDeleted())));
    return scopedQuery(query, request);
  }

  static String assetFieldQuery(
      String fieldName,
      String fieldValue,
      String requiredExistsField,
      List<String> entityTypes,
      LineageSceneRequest request) {
    BoolQuery.Builder query = new BoolQuery.Builder().must(fieldClause(fieldName, fieldValue));
    if (!nullOrEmpty(requiredExistsField)) {
      query.must(clause -> clause.exists(exists -> exists.field(requiredExistsField)));
    }
    if (!nullOrEmpty(entityTypes)) {
      query.filter(termsClause("entityType", entityTypes));
    }
    return scopedQuery(query, request);
  }

  static String assetTermsQuery(
      String fieldName, List<String> fieldValues, LineageSceneRequest request) {
    return scopedQuery(new BoolQuery.Builder().must(termsClause(fieldName, fieldValues)), request);
  }

  private static Query termsClause(String fieldName, List<String> fieldValues) {
    List<FieldValue> values = fieldValues.stream().map(FieldValue::of).toList();
    return Query.of(
        clause ->
            clause.terms(terms -> terms.field(fieldName).terms(value -> value.value(values))));
  }

  private static String scopedQuery(BoolQuery.Builder query, LineageSceneRequest request) {
    if (request.queryFilter() != null) {
      query.must(request.queryFilter());
    }
    return scopedQuery(query, request.subjectContext());
  }

  static Query domainAccessClause(SubjectContext subjectContext) {
    if (!LineageDomainFilter.shouldApply(subjectContext)) {
      return null;
    }
    BoolQuery.Builder allowed =
        new BoolQuery.Builder()
            .minimumShouldMatch("1")
            .should(
                clause ->
                    clause.bool(
                        domainless ->
                            domainless.mustNot(
                                missing ->
                                    missing.exists(exists -> exists.field(DOMAINS_FQN_FIELD)))));
    for (EntityReference domain : subjectContext.getUserDomains()) {
      if (domain != null && !nullOrEmpty(domain.getFullyQualifiedName())) {
        String domainFqn = domain.getFullyQualifiedName();
        allowed.should(
            clause -> clause.term(term -> term.field(DOMAINS_FQN_FIELD).value(domainFqn)));
        allowed.should(
            clause ->
                clause.prefix(prefix -> prefix.field(DOMAINS_FQN_FIELD).value(domainFqn + ".")));
      }
    }
    return allowed.build()._toQuery();
  }

  static String containerQuery(String fieldName, String fieldValue, LineageSceneRequest request) {
    return scopedQuery(
        new BoolQuery.Builder().must(fieldClause(fieldName, fieldValue)), request.subjectContext());
  }

  private static Query fieldClause(String fieldName, String fieldValue) {
    return Query.of(
        clause ->
            clause.wildcard(
                wildcard -> wildcard.field(fieldName).value(fieldValue).caseInsensitive(true)));
  }

  private static String scopedQuery(BoolQuery.Builder query, SubjectContext subjectContext) {
    Query domainScope = domainAccessClause(subjectContext);
    if (domainScope != null) {
      query.must(domainScope);
    }
    return queryJson(query.build()._toQuery());
  }

  static String queryJson(Query query) {
    StringWriter writer = new StringWriter();
    try (JsonGenerator generator = JSON_MAPPER.jsonProvider().createGenerator(writer)) {
      generator.writeStartObject().writeKey("query");
      query.serialize(generator, JSON_MAPPER);
      generator.writeEnd();
    }
    return writer.toString();
  }
}
