SELECT COUNT(*) AS violations
FROM (
  SELECT k.k0, k.k1
  FROM (
    SELECT DISTINCT t0."tenant_id" AS k0, t0."customer_id" AS k1, t1."tier" AS v0
    FROM "shop"."crm_customers" t0
    JOIN "shop"."crm_customer_profile" t1 ON t1."tenant" = t0."tenant_id" AND t1."customer" = t0."customer_id"
    WHERE t0."tenant_id" IS NOT NULL
      AND t0."customer_id" IS NOT NULL
      AND t1."tier" IS NOT NULL
  ) k
  GROUP BY k.k0, k.k1
  HAVING COUNT(*) > 1
) c
