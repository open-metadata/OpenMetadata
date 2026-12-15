SELECT t0.`id`, t1.`id`, t1.`name`
FROM `shop`.`orders` t0
JOIN `shop`.`customers` t1 ON t1.`id` = t0.`customer_id`
WHERE t0.`id` = 31
  AND t1.`id` IS NOT NULL
  AND t1.`id` > 1
ORDER BY t1.`id`
LIMIT 26
