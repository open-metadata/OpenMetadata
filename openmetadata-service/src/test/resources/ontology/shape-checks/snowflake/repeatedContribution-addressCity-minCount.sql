SELECT COUNT(*) AS violations
FROM (
  SELECT k.k0
  FROM (
    SELECT DISTINCT t0."id" AS k0, t1."city" AS v0
    FROM "shop"."customers" t0
    LEFT JOIN "shop"."customer_addresses" t1 ON t1."customer_id" = t0."id"
    WHERE t0."id" IS NOT NULL
  ) k
  GROUP BY k.k0
  HAVING SUM(CASE WHEN k.v0 IS NOT NULL THEN 1 ELSE 0 END) < 2
) c
