SELECT COUNT(*) AS records
FROM (
  SELECT DISTINCT t0.`tenant_id` AS k0, t0.`customer_id` AS k1
  FROM `shop`.`crm_customers` t0
  WHERE t0.`tenant_id` IS NOT NULL
    AND t0.`customer_id` IS NOT NULL
) k
LIMIT 1
