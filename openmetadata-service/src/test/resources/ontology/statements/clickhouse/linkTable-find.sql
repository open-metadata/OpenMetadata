SELECT t0.`id`, t0.`channel`
FROM `shop`.`orders` t0
WHERE t0.`id` IS NOT NULL
LIMIT 25
