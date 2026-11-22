SELECT t0."id", COUNT(*) AS records
FROM "shop"."orders" t0
JOIN "shop"."order_items" t1 ON t1."order_id" = t0."id"
JOIN "shop"."products" t2 ON t2."sku" = t1."product_sku"
WHERE t0."id" IS NOT NULL
  AND t2."sku" IS NOT NULL
GROUP BY t0."id"
ORDER BY records DESC, t0."id"
LIMIT 8
