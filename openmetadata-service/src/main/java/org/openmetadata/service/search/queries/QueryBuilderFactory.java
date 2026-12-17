package org.openmetadata.service.search.queries;

import java.util.List;

public interface QueryBuilderFactory {

  OMQueryBuilder matchNoneQuery();

  OMQueryBuilder matchAllQuery();

  OMQueryBuilder boolQuery();

  OMQueryBuilder termQuery(String field, String value);

  OMQueryBuilder termQuery(String field, boolean value);

  OMQueryBuilder termsQuery(String field, List<String> values);

  OMQueryBuilder prefixQuery(String field, String prefix);

  OMQueryBuilder existsQuery(String field);

  OMQueryBuilder nestedQuery(String path, OMQueryBuilder query);
}
