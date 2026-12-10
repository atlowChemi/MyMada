// REMOTE is replaced by the benchmark bundler, or supplied by the Node runner.
import { createVerifier } from 'fast-jwt';
import buildGetJwks from 'get-jwks';
let verify;
export default {
  async fetch(request) {
    const input = await request.json();
    if (!verify) {
      const jwks = REMOTE
        ? buildGetJwks({ issuersWhitelist: ['https://keys.test'], jwksPath: '/jwks' })
        : undefined;
      verify = createVerifier({
        key: REMOTE
          ? async ({ header }) =>
              jwks.getPublicKey({ domain: 'https://keys.test', alg: header.alg, kid: header.kid })
          : input.pem,
        algorithms: ['RS256'],
        allowedIss: 'https://securetoken.google.com/test',
        allowedAud: 'test',
        requiredClaims: ['sub', 'exp', 'iat', 'auth_time'],
        cache: false,
      });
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
        } catch (error) {
          if (i === 0) {
            outcomes.push(false);
            console.log(error.message, error.originalError?.message);
          }
        }
      }
    }
    return Response.json(outcomes);
  },
};
