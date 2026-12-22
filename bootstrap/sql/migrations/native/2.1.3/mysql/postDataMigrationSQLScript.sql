-- Data products no longer carry `lifecycleStage`: lifecycle playbooks own a data product's stage
-- through `entityStatus`, and the ODPS export now derives its status from it (issue #38967). The
-- schema rejects unknown fields, so a stored row or version snapshot that still carries the key
-- would fail to load. Only the key goes: its value is not copied into `entityStatus` or anywhere
-- else, since no feature ever set it on purpose. The version prefix keeps the scan on
-- `extension_index`.
UPDATE data_product_entity
SET json = JSON_REMOVE(json, '$.lifecycleStage')
WHERE JSON_CONTAINS_PATH(json, 'one', '$.lifecycleStage');

UPDATE entity_extension
SET json = JSON_REMOVE(json, '$.lifecycleStage')
WHERE extension LIKE 'dataProduct.version.%'
  AND JSON_CONTAINS_PATH(json, 'one', '$.lifecycleStage');
