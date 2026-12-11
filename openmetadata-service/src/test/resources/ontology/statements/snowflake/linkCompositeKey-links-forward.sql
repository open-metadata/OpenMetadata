SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0."id" AS k0, t0."tenant" AS r0, t0."branch" AS r1
  FROM "shop"."employees" t0
  WHERE t0."id" IS NOT NULL
    AND t0."tenant" IS NOT NULL
    AND t0."branch" IS NOT NULL
) k
