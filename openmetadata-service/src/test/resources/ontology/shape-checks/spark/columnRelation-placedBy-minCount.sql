SELECT COUNT(*) AS violations
FROM (
  SELECT k.k0
  FROM (
    SELECT DISTINCT t0.`id` AS k0, t0.`customer_id` AS v0
    FROM `shop`.`orders` t0
    WHERE t0.`id` IS NOT NULL
  ) k
  GROUP BY k.k0
  HAVING SUM(CASE WHEN k.v0 IS NOT NULL THEN 1 ELSE 0 END) < 1
) c
