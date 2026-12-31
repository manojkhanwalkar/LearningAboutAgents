# Lessons every agent applies

Read once by each agent. Add a line each time an independent review finds a new class of defect. The builder treats
the lists as "avoid these", the reviewer as "hunt for these", and each finding is reproduced by a failing test before
it is fixed.

## Tests and claims

1. **Every wait has a timeout.** A regression fails with a named assertion, never hangs. Helper threads are daemons
   and gates are released in `finally`.
2. **Errors cross threads.** Catch `Throwable` on helper threads and rethrow; a body still alive after `join` fails.
3. **Prove tests honest.** Run the test against a mutant of the bug in a scratch copy, never in the worktree; a mutant
   that hangs or fails to compile is not "killed". Ask of each test what breaks if the fix is removed.
4. **No claim without a test.** A guide or Javadoc sentence no test can back is reworded ("unbacked: reworded"). Name
   the exceptions.
5. **Guides quote real output.** Run the sample with its placeholder, copy the numbers, and run it again after fixes.
6. **No `System.exit` on a path a test runs.** Return a result and map it to an exit code in `main`.
7. **Numbers are measured** (`scripts/pr-facts.sh`, the coverage report), never copied from another agent's reply.
8. **A local gate is CI's gate.** Run `scripts/ci-local.sh`, and again after each cherry-pick or merge; a "Checkstyle
   clean" claim from a narrower command has been wrong.
9. **A fix that adds logic is read again** (delta review of that commit) before merge.
10. **Wait, don't poll.** A long build or test run is one foreground call with the Bash `timeout` at 600000, never a
    background call checked with `sleep`; a build that cannot finish inside that limit is one background call that
    reports once on exit. The token review counted about 800 polling commands across the example build.

## Bug classes reviewers keep finding here

1. **A gate that passes when it should fail.** Empty input, a skipped file, a check that never ran, a metric held for
   the candidate only, or a stale report from an earlier run must all fail closed.
2. **Fail-open parsing.** Match a label only at the start of a line (`llm.Replies`); anything unreadable takes the
   cautious path. Never decide by `contains` on the whole reply.
3. **Unicode gets past a text rule.** Try U+2028, format characters (`\p{Cf}`, zero width), fullwidth and combining
   forms, and case folds such as U+017F and U+212A.
4. **A cap on one path only, or applied too early or late.** One place every path goes through. Grading or redacting a
   cut copy hides what was cut; a cut can split a secret or a surrogate pair.
5. **One failure aborts or shrinks the batch.** A model or agent exception on one case is recorded as an error, not
   thrown out of the run or dropped from the denominator.
6. **Untrusted data trusted.** Ids, labels and trust come from the source, not from the hit, reply or file itself.
7. **State that grows or is assumed unique.** Per-ticket and per-user maps need a bound; files shared by two processes
   are not protected by an in-memory lock; write by replace, and test a corrupt or half-written file.
8. **Work after a deadline or interrupt.** Check both before every model call or effect, keep the interrupt flag, and
   shut executors down on every path.
9. **Arithmetic.** Overflow, zero denominators (`n/a`, never a number), cents and sign, extreme quantiles.
10. **Regex cost and reach.** A pattern over a long reply must not be quadratic; a broad pattern matches innocent text.
11. **A join that merges items.** Joining sentences or list items must split back into the same items; anything past a
    cap is treated as unsupported, not silently dropped.
12. **Parallel pull requests editing one shared table.** Use one file per unit plus an index, or `merge=union` for
    append-only tables; on a conflict keep both sides' rows.
