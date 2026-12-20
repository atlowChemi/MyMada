INSERT INTO activation_resends(request_id,id) SELECT :id,:retryId WHERE changes()=1;
