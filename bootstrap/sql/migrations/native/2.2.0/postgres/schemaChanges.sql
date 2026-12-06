ALTER TABLE change_request ADD COLUMN IF NOT EXISTS dataProductId VARCHAR(36)
  GENERATED ALWAYS AS (json ->> 'dataProductId') STORED;
CREATE INDEX IF NOT EXISTS change_request_data_product_index
  ON change_request (dataProductId, updatedAt, id);
