SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0."id" AS k0, t0."customer_id" AS r0
  FROM "shop"."orders" t0
  WHERE t0."id" IS NOT NULL
    AND t0."customer_id" IS NOT NULL
) k
