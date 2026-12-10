# jose versus fast-jwt

**Recommendation: retain jose for this Worker.** fast-jwt is faster in the
Node-only static-key microbenchmark, but its tested RS256 path fails in our
local Workers runtime even with Node compatibility enabled.

## Reproduce

From the repository root:

```sh
pnpm install --frozen-lockfile
pnpm --filter @mymada/jwt-comparison compare
```

This separate workspace package is a manual comparison, not an application
dependency or a normal CI job. It generates fresh RSA keys and synthetic tokens.
JWKS fetches are intercepted locally; it accesses no Firebase or Cloudflare
account. `results.json` is ignored.

## December 10, 2026 results

Versions: jose 6.3.1, fast-jwt 6.3.7, get-jwks 11.0.3, esbuild 0.28.2,
Miniflare 5.20261207.1 / workerd 1.20261207.1, Node 26.15.0.
macOS ARM64; Worker compatibility date 2026-12-08.

| Measurement                                         |        jose |                             fast-jwt |
| --------------------------------------------------- | ----------: | -----------------------------------: |
| Valid RS256 token in local workerd                  |        Pass | Fail, including with `nodejs_compat` |
| JWT + remote JWKS test bundle, minified gzip        | 7,252 bytes |                         81,542 bytes |
| Local workerd, 1,000 warm JWKS-backed verifications |    17.49 ms | Not measurable: valid token rejected |
| Node, 1,000 warm static-key verifications           |    28.89 ms |                             13.63 ms |
| Node, 1,000 warm JWKS-backed verifications          |    27.90 ms |                             44.03 ms |

The fast-jwt/JWKS column includes its documented get-jwks integration. These
bundle sizes are isolated test entrypoints, not the entire Syncular Worker.

The Workers failure occurs for both a static PEM and a JWKS-derived PEM:

```text
Cannot verify the signature.
The "options.key" property must be of type string or an instance of ArrayBuffer,
Buffer, TypedArray, DataView, or Object. Received an instance of PublicKeyObject
```

The same verifier entrypoints accept valid tokens in Node. This is evidence of
a compatibility problem in the tested runtime/build, not a claim that fast-jwt
cannot work in any Workers version or with a workaround.

## Method and limits

- RS256/2048-bit keys, 100 different tokens, seven batches of 1,000 verifications;
  report the median after warmup. fast-jwt verified-token caching is disabled,
  matching its default and avoiding comparison of a cached result with crypto.
- Both are configured with an explicit algorithm, issuer, audience and required
  claims, plus the same MyMada subject/issuance/authentication-time checks.
- jose rejected all 11 negative cases: expiry, audience, issuer, future `nbf`,
  future `iat`, future `auth_time`, reserved wildcard subject, wrong signature,
  missing expiry, wrong algorithm and malformed input.
- JWKS tests exercise two published key IDs. jose made one key fetch and zero
  additional fetches during the warm benchmark. This does not simulate a live
  Google key rollover or establish outage behavior.
- Workers timings are external wall-clock measurements around local requests,
  including local transport overhead. They are not deployed-edge CPU billing,
  throughput, or application latency measurements. Cold timings are retained in
  raw output but are not meaningful comparative conclusions from one sample.
- Firebase's live account lookup is outside this microbenchmark. Neither JWT
  library performs our account-disablement/revocation checks.

For this service, jose's Web Crypto support, built-in remote JWKS handling and
smaller tested bundle outweigh the static-key Node result. Revisit if fast-jwt's
Workers compatibility is verified and end-to-end measurements show a benefit.
