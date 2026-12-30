SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.`id` AS k0, t1.`id` AS r0
  FROM `shop`.`customers` t0
  JOIN `shop`.`orders` t1 ON t1.`customer_id` = t0.`id`
  WHERE t0.`id` IS NOT NULL
    AND t1.`id` IS NOT NULL
) k
