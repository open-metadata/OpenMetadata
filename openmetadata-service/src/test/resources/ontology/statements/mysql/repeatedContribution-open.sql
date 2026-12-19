SELECT t0.`id`, t0.`name`, t1.`city`, t1.`country`
FROM `shop`.`customers` t0
LEFT JOIN `shop`.`customer_addresses` t1 ON t1.`customer_id` = t0.`id`
WHERE t0.`id` = 1
LIMIT 101
