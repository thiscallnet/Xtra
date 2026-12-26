# Resume a long investigation

Keep a short handoff outside the checkout in a private directory. Use Python 3.9 or later
from the repository root. Supply short, sanitized notes and existing evidence files.
Do not include credentials, user data or raw provider output.

```powershell
python tools/investigation.py save ../progress.json --check "JVM suite passed" --evidence ../unit.log --question "Does rotation reproduce the failure?" --next-command "git status --short"
python tools/investigation.py resume ../progress.json
```

Save creates a new file without overwriting an old one. It captures the current commit,
paths in its last change, working tree status and your notes. Repeat `--check` and
`--evidence` as needed. Only open checkpoints you created. Resume displays the next
command as text and never executes it.

If a service provides a retry time, record it with `--retry-at 2030-01-02T03:04:05+00:00`.
Resume exits 75 while that time is in the future on an otherwise matching checkpoint.
It never schedules a retry or calls a provider. Stale or incomplete work exits 1.
Invalid inputs exit 2. A match exits 0 and still needs manual inspection of test
outcomes and artifact identity. The helper compares SHA-256 digests of the evidence files.
Any dirty source state at save or resume requires fresh verification.
Inspect ignored local build settings separately. They do not appear in Git status.
