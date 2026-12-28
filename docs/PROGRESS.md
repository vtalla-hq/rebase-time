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
- History scan, 2026-12-27: no secrets, personal data or licensed data in any commit; one author, the noreply address.

## In progress
- Speed is done and in `docs/RESULTS.md`. Kills are running (WSL, log `~/rebase-chaos/row-1000.log`):
  `bash chaos/chaos.sh run --label row-1000 --claim row-level --kills 1000 --kills-per-chunk 20 --rows 8000 --batch 1 --chunks 1`
  in a loop. It resumes from `data/chaos/row-1000/` and writes its section to `docs/RESULTS.md` at the last kill.
  An earlier set of 4 pairs, before the review's fixes, is in `bench-pairs.md`; it isn't published.

## Next
- When the kills finish: README's kill line and table, DEFEND 4 and 18, `RESULTS` in `console/src/screens/FrontPage.tsx` and the
  sentence there, all from the row-1000 section.
- P1: fresh clone, CI, live page, final report. The page's GitHub links work once the repo is public.
