SELECT t0.`id`, t2.`sku`, t2.`title`
FROM `shop`.`orders` t0
JOIN `shop`.`order_items` t1 ON t1.`order_id` = t0.`id`
JOIN `shop`.`products` t2 ON t2.`sku` = t1.`product_sku`
WHERE t0.`id` = 1
  AND t2.`sku` IS NOT NULL
  AND t2.`sku` > 'A-1'
ORDER BY t2.`sku`
LIMIT 26
