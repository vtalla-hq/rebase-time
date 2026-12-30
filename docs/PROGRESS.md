# Progress

For whoever continues this work. Rules: `~/portfolio/MASTER2.md`.

## Done
- B1 code: `RowLevelPaymentClaim`, the default since `89707da`. All contract tests run, none skipped (one was added after
  the review). The race test passed 50 times in a row, and seven deliberately broken versions each failed a test.
- B1 review 1 (new Opus agent): no way found to run and move one payment at once. Fixed in `4babab4`: an undo refused while
  another migration scans, and a lease that ignored the batch size on small tables. Both have a test that failed before.
  Left as a known limit: a payment held for long stalls the batch that contains it, under both claims.
- B1 review 2 (another new Opus agent): both fixes hold. Fixed since: a migration could complete over a payment that was undone
  behind its back, an API cancel waited for a scan page, two scans could deadlock, two contract tests were timing sensitive.
  Each fix was removed on purpose and its test failed. The contract now has 14 tests.
- Review 3 (Neon): no bug in those fixes. It recomputed the speed section from the raw runs and checked the documents. One wrong
  line reference and one test that caught its bug half the time are fixed.
- Front page in `console/` (Neon), checked by the head and reviewed by an Opus agent that had not seen it; its points are fixed.
- Fresh clone of `a1ad313`, 2026-12-27: `./mvnw verify` passes (319 tests; 3 skipped, all for the old whole-table claim), and
  `npm ci && npm run check` in `console/` passes (35 tests). Later commits only change documents and front page numbers.
- History scan, repeated 2026-12-28 over all 57 commits up to `528e4d8`: no secrets, personal data or licensed data; one author,
  the noreply address.
- Checked again on `528e4d8`, 2026-12-28: all Java tests, `npm run check` (35), `npm run e2e` (20), CI and Security. The live page
  has the new numbers, no sideways scroll at 360, 390, 768 and 1440, and no console errors.
- Speed of both claims: "Speed of the two claims, side by side" in `docs/RESULTS.md`.
- 1,000 kills with the row-level claim, finished 2026-12-28 01:40 EST: 0 double runs, 0 missed runs, 0 lost bookings. Totals
  recomputed from the 66 raw chunks and equal. README, DEFEND 4 and 18, the front page and `chaos/README.md` use this run.
- Console visual upgrade (`b9febcf`, 2026-12-30): precision horology obsidian-graphite dark & slate-light tokens, integrated demo telemetry strip, interactive `2025c → 2026f` `RebaseScrubber` on Migration view, `System proof` (`#/proof`) view grounded verbatim in `docs/RESULTS.md`, and row day-strip shift connectors. Verified via `npm run check` (`api:check`, `oxlint` 0 warnings, `tsc -b && vite build`, `vitest run` 36/36), `npm run build:demo`, `npm run e2e` (20/20 Playwright + axe-core light/dark desktop/phone), and `1440px`/`390px` screenshot inspection via `e2e/shots.mjs`.

## Next
- The coordinator makes the repo public. The front page's GitHub links work once that is done.
- Known limits: see "Limits and what's not done" in the README.
