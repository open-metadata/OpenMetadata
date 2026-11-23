SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0."sku" AS k0, t1."order_id" AS r0
  FROM "shop"."products" t0
  JOIN "shop"."order_items" t1 ON t1."product_sku" = t0."sku"
  WHERE t0."sku" IS NOT NULL
    AND t1."order_id" IS NOT NULL
) k
