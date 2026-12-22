SELECT t0."sku", t0."title", COUNT(*) AS records
FROM "shop"."products" t0
JOIN "shop"."order_items" t1 ON t1."product_sku" = t0."sku"
JOIN "shop"."orders" t2 ON t2."id" = t1."order_id"
WHERE t0."sku" IS NOT NULL
  AND t2."id" IS NOT NULL
GROUP BY t0."sku", t0."title"
ORDER BY records DESC, t0."sku"
LIMIT 8
