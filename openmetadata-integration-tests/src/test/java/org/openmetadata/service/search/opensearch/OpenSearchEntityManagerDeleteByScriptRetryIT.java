package org.openmetadata.service.search.opensearch;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.tests.search.ScriptedDeleteRetryBase;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.service.search.EntityManagementClient;
import org.openmetadata.service.search.SearchUtils;
import os.org.opensearch.client.opensearch._types.BuiltinScriptLanguage;
import os.org.opensearch.client.opensearch._types.BulkByScrollFailure;
import os.org.opensearch.client.opensearch._types.Refresh;
import os.org.opensearch.client.opensearch._types.Script;
import os.org.opensearch.client.opensearch.core.DeleteByQueryRequest;
import os.org.opensearch.client.opensearch.core.DeleteByQueryResponse;
import os.org.opensearch.client.opensearch.core.UpdateRequest;
import os.org.opensearch.client.opensearch.core.UpdateResponse;
import os.org.opensearch.client.opensearch.core.bulk.BulkOperation;

@Execution(ExecutionMode.CONCURRENT)
class OpenSearchEntityManagerDeleteByScriptRetryIT extends ScriptedDeleteRetryBase {
  @BeforeAll
  static void onlyOnOpenSearch() {
    assumeTrue(
        "opensearch".equalsIgnoreCase(System.getProperty("searchType", "elasticsearch")),
        "needs the opensearch client");
  }

  private static final long STALE_SEQ_NO = 1_000_000L;
  private static final Script BROKEN_SCRIPT =
      Script.of(
          s ->
              s.inline(
                  i ->
                      i.lang(l -> l.builtin(BuiltinScriptLanguage.Painless))
                          .source("ctx._source.")));

  private OpenSearchClient connection;
  private os.org.opensearch.client.opensearch.OpenSearchClient client;
  private OpenSearchEntityManager manager;

  @Override
  protected String engineUrl() {
    return "http://"
        + TestSuiteBootstrap.getSearchHost()
        + ":"
        + TestSuiteBootstrap.getSearchPort();
  }

  @Override
  protected void connect(ElasticSearchConfiguration config) {
    connection = new OpenSearchClient(config);
    client =
        new os.org.opensearch.client.opensearch.OpenSearchClient(
            connection.getNewClient()._transport()) {
          @Override
          public DeleteByQueryResponse deleteByQuery(DeleteByQueryRequest request)
              throws IOException {
            if (keepConflicting) {
              try {
                rewriteWithoutRefresh();
              } catch (Exception e) {
                throw new IOException(e);
              }
            }
            DeleteByQueryResponse response = super.deleteByQuery(request);
            conflicts.add(response.versionConflicts());
            if (reportTimeout || reportShardFailure) {
              response = spy(response);
              if (reportTimeout) doReturn(true).when(response).timedOut();
              if (reportShardFailure)
                doReturn(List.of(mock(BulkByScrollFailure.class))).when(response).failures();
            }
            return response;
          }

          @Override
          @SuppressWarnings("unchecked")
          public <T, P> UpdateResponse<T> update(UpdateRequest<T, P> request, Class<T> type)
              throws IOException {
            return !failThisWrite()
                ? super.update(request, type)
                : super.update((UpdateRequest<T, P>) failing(request.index(), request.id()), type);
          }
        };
    manager = new OpenSearchEntityManager(client);
  }

  private UpdateRequest<Map<String, Object>, Map<String, Object>> failing(String index, String id) {
    return UpdateRequest.of(
        u -> {
          u.index(index).id(id);
          return writeFailure == WriteFailure.CONFLICT
              ? u.ifSeqNo(STALE_SEQ_NO).ifPrimaryTerm(1L).doc(Map.of("value", 0))
              : u.script(BROKEN_SCRIPT);
        });
  }

  @Override
  protected List<SearchUtils.BulkItemFailure> conflictingAndRejectedBulk(
      String conflicted, String rejected) throws IOException {
    BulkOperation stale =
        BulkOperation.of(
            o ->
                o.update(
                    u ->
                        u.index(index)
                            .id(conflicted)
                            .ifSeqNo(STALE_SEQ_NO)
                            .ifPrimaryTerm(1L)
                            .document(Map.of("value", 0))));
    BulkOperation broken =
        BulkOperation.of(o -> o.update(u -> u.index(index).id(rejected).script(BROKEN_SCRIPT)));
    return OpenSearchEntityManager.bulkItemFailures(
        client.bulk(b -> b.refresh(Refresh.True).operations(List.of(stale, broken))));
  }

  @Override
  protected void closeClient() throws Exception {
    if (connection != null) connection.close();
  }

  @Override
  protected void deleteByScript() throws Exception {
    manager.deleteByScript(index, SCRIPT, PARAMS);
  }

  @Override
  protected EntityManagementClient manager() {
    return manager;
  }

  @Override
  protected void deleteOnce() throws Exception {
    client.deleteByQuery(manager.buildDeleteByScriptRequest(index, SCRIPT, PARAMS));
  }
}
