SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.`id` AS k0
  FROM `shop`.`orders` t0
  LEFT JOIN `shop`.`customers` t1 ON t1.`id` = t0.`customer_id`
  WHERE t0.`id` IS NOT NULL
    AND t0.`customer_id` IS NOT NULL
    AND t1.`id` IS NULL
) c
