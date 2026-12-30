SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0."id" AS k0
  FROM "shop"."orders" t0
  JOIN "shop"."order_items" t1 ON t1."order_id" = t0."id"
  WHERE t0."id" IS NOT NULL
    AND t1."quantity" < 1
) c
