SELECT COUNT(*) AS violations
FROM (
  SELECT k.k0, k.k1
  FROM (
    SELECT DISTINCT t0.`tenant_id` AS k0, t0.`customer_id` AS k1, t1.`tier` AS v0
    FROM `shop`.`crm_customers` t0
    LEFT JOIN `shop`.`crm_customer_profile` t1 ON t1.`tenant` = t0.`tenant_id` AND t1.`customer` = t0.`customer_id`
    WHERE t0.`tenant_id` IS NOT NULL
      AND t0.`customer_id` IS NOT NULL
  ) k
  GROUP BY k.k0, k.k1
  HAVING SUM(CASE WHEN k.v0 IS NOT NULL THEN 1 ELSE 0 END) < 1
) c
