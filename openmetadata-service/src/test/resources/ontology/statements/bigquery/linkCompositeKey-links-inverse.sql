SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.`tenant_id` AS k0, t0.`branch_id` AS k1, t1.`id` AS r0
  FROM `shop`.`branches` t0
  JOIN `shop`.`employees` t1 ON t1.`tenant` = t0.`tenant_id` AND t1.`branch` = t0.`branch_id`
  WHERE t0.`tenant_id` IS NOT NULL
    AND t0.`branch_id` IS NOT NULL
    AND t1.`id` IS NOT NULL
) k
