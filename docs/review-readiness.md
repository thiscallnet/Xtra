# Group related fixes before pushing

Use this optional checklist when several related findings arrive in a review round. Read the
conversation and inline comments, check them against the code, and finish the fixes already
known for this revision together. Keep independent changes separate. Send urgent corrections
promptly.

1. Inspect the diff and record the full commit ID before testing.
2. Run focused checks and capture the relevant evidence. Inspect the results.
3. From the repository root, report the outcomes and any unfinished fixes.

```powershell
$tested = git rev-parse HEAD
# Run the checks and save their output outside the checkout.
python tools/review_readiness.py --tested-head $tested --check unit=pass --evidence ../unit.log
```

Repeat `--check`, `--evidence` and `--pending "fix description"` as needed. A bare invocation
lists gaps. Exit 0 means the supplied checklist is complete, 1 means something is outstanding.
The tool checks the checkout and file presence. Check outcomes are self-reported. Confirm
that each file actually came from that revision and contains no sensitive information before
sharing it. The tool installs no hooks and never commits, pushes or uploads evidence.

Evaluate by comparing pushes per review round, cancelled runner time and time to first useful
feedback across similar changes. Keep the existing review and CI gates.
