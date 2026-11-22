SELECT COUNT(*) AS records
FROM (
  SELECT DISTINCT t0.`id` AS k0
  FROM `shop`.`parties` t0
  WHERE t0.`id` IS NOT NULL
    AND t0.`kind` = 'organization'
) k
LIMIT 1
