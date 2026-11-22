SELECT t0."id", t0."name", COUNT(*) AS records
FROM "shop"."customers" t0
JOIN "shop"."orders" t1 ON t1."customer_id" = t0."id"
WHERE t0."id" IS NOT NULL
  AND t1."id" IS NOT NULL
GROUP BY t0."id", t0."name"
ORDER BY records DESC, t0."id"
LIMIT 8
