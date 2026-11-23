SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.`sku` AS k0, t1.`tenant` AS r0, t1.`order_no` AS r1
  FROM `shop`.`products` t0
  JOIN `shop`.`order_lines` t1 ON t1.`sku` = t0.`sku`
  WHERE t0.`sku` IS NOT NULL
    AND t1.`tenant` IS NOT NULL
    AND t1.`order_no` IS NOT NULL
) k
