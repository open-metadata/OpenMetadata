SELECT t0.`id`, t0.`name`, t0.`email`
FROM `shop`.`customers` t0
WHERE t0.`id` IS NOT NULL
LIMIT 25
