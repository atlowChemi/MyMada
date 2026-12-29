INSERT INTO alert_fanout(id,members,due_at)
SELECT :id,json_group_array(id),:now FROM (
  SELECT id FROM alert_incidents WHERE state='open' AND notify_at<=:now
  ORDER BY notify_at,id LIMIT 25
) HAVING count(*)>0;
