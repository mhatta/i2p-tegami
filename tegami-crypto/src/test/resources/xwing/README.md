# X-Wing test vectors

`draft-10-test-vectors.json` is `spec/test-vectors.json` from
<https://github.com/dconnolly/draft-connolly-cfrg-xwing-kem> at tag
`draft-connolly-cfrg-xwing-kem-10` (commit `9b6ce9e614811dba8d46841052f3883cbc4c1a65`),
copied unmodified. SHA-256 of the file:

    409efe197550b22985b4a0419418a0c5f2c2b193426c55bd998399ec8d3e614d

The same vectors appear in Appendix C of draft-connolly-cfrg-xwing-kem-10.
The algorithm text is identical in drafts -07 to -11; -11 changed only the
date and an author affiliation.

Fields: `seed` (decapsulation key), `sk` (equal to `seed`), `pk`, `eseed`
(encapsulation randomness), `ct`, `ss`.
