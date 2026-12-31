# Project Rules (CBSync)

## Session Handoff
- At the start of every session, read `PROGRESS.md`, `protocol_spec.md`, and `ARCHITECTURE.md` (if they exist) before editing code.
- Never dump full decompiled files from `roadsync-src/` into context; use targeted grep and small line ranges.
- At the end of a milestone, update `PROGRESS.md` with what was built, verified, and what is next.

## Git Rules
- NEVER stage or commit `.apk`, `.log`, `roadsync-src/`, `ref-scooterlink/`, or API keys.
- When a milestone builds cleanly and I confirm it works, run `git status`, stage only our project files, and make a clear conventional commit (e.g., `feat: ...`).
- Do NOT run `git push` automatically—leave pushing to me.
