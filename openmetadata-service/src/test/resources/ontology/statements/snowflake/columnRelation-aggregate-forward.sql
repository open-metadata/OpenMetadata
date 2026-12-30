SELECT t0."id", COUNT(*) AS records
FROM "shop"."orders" t0
JOIN "shop"."customers" t1 ON t1."id" = t0."customer_id"
WHERE t0."id" IS NOT NULL
  AND t1."id" IS NOT NULL
GROUP BY t0."id"
ORDER BY records DESC, t0."id"
LIMIT 8
