SELECT COUNT(*) AS violations
FROM (
  SELECT k.k0
  FROM (
    SELECT DISTINCT t0."id" AS k0, t1."city" AS v0
    FROM "shop"."customers" t0
    JOIN "shop"."customer_addresses" t1 ON t1."customer_id" = t0."id"
    WHERE t0."id" IS NOT NULL
      AND t1."city" IS NOT NULL
  ) k
  GROUP BY k.k0
  HAVING COUNT(*) > 2
) c
