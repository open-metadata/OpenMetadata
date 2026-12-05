ALTER TABLE change_request
  ADD COLUMN dataProductId VARCHAR(36)
    GENERATED ALWAYS AS (NULLIF(JSON_UNQUOTE(JSON_EXTRACT(json, '$.dataProductId')), 'null')) STORED,
  ADD INDEX change_request_data_product_index (dataProductId, updatedAt, id);
