INSERT INTO activation_credentials(request_id,code_verifier,link_verifier)
SELECT :id,:codeVerifier,:linkVerifier WHERE changes()=1;
