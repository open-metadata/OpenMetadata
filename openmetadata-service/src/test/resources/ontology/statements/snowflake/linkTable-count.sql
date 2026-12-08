SELECT COUNT(*) AS records
FROM (
  SELECT DISTINCT t0."sku" AS k0
  FROM "shop"."products" t0
  WHERE t0."sku" IS NOT NULL
) k
LIMIT 1
