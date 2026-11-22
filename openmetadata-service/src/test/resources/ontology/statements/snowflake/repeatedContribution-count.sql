SELECT COUNT(*) AS records
FROM (
  SELECT DISTINCT t0."id" AS k0
  FROM "shop"."customers" t0
  WHERE t0."id" IS NOT NULL
) k
LIMIT 1
