# Progress

For whoever continues this work. Rules: `~/portfolio/MASTER2.md`.

## Done
- B1 code (2026-12-27): `RowLevelPaymentClaim`, chosen with `rebase.claim=row-level`. All 12 contract tests run, none skipped.
  The race test passed 50 times in a row. Six deliberately broken versions each failed at least one test.

## In progress
- B1 speed: 5 alternating pairs of `chaos.sh bench --rows 20000 --batch 100 --load 50`, coarse against row-level.
- B1 review by a new Opus agent. Site by a Neon agent, in `console/` only.

## Next
- Make row-level the default if speed and review support it, then the 1,000-kill run:
  `bash chaos/chaos.sh run --label row-1000 --claim row-level --kills 1000 --kills-per-chunk 20 --rows 8000 --batch 1 --chunks 1`
  in a loop until it prints the verdict. It resumes from `data/chaos/row-1000/`.
- P1: README, DEFEND, OWNER_TASK as a walkthrough, decision 0004, history scan, fresh clone.
- Agents: B1 review = delegate "Rebase B1: adversarial review"; site = delegate "Rebase site: a front page". Bench log: WSL ~/rebase-chaos/bench-pairs.md
- Uncommitted on purpose until the speed result: the switch of the default to row-level (ClaimConfiguration, both application.yml, docker-compose.yml, CONTRACT, decision 0004).
