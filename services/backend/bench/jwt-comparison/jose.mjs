import { jwtVerify, importSPKI, createRemoteJWKSet } from 'jose';
let verify;
export default {
  async fetch(request) {
    const input = await request.json();
    if (!verify) {
      const key = REMOTE
        ? createRemoteJWKSet(new URL('https://keys.test/jwks'))
        : await importSPKI(input.pem, 'RS256');
      verify = async (token) =>
        (
          await jwtVerify(token, key, {
            algorithms: ['RS256'],
            issuer: 'https://securetoken.google.com/test',
            audience: 'test',
            requiredClaims: ['sub', 'exp', 'iat', 'auth_time'],
          })
        ).payload;
    }
    const outcomes = [];
    for (let i = 0; i < input.iterations; i++) {
      for (const token of input.tokens) {
        try {
          const payload = await verify(token);
          if (
            !payload.sub ||
            payload.sub === '*' ||
            payload.sub.length > 128 ||
            typeof payload.iat !== 'number' ||
            payload.iat > Date.now() / 1000 ||
            payload.iat < 0 ||
            typeof payload.auth_time !== 'number' ||
            payload.auth_time > Date.now() / 1000 ||
            payload.auth_time < 0
          )
            throw Error('claims');
          if (i === 0) outcomes.push(true);
        } catch {
          if (i === 0) outcomes.push(false);
        }
      }
    }
    return Response.json(outcomes);
  },
};
