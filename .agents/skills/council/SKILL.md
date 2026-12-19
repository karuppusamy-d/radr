---
name: council
description: Convene Sol and Neon for independent feedback when the user asks for a council or a multi-model review. Add Opus only when requested. Use for code, UI, plans, or design decisions.
---

# Council

Run Sol and Neon by default. Add Opus only when the user explicitly requests Opus. See [reviewers.md](references/reviewers.md) for exact models, invocation, and handling missing reviewers. Keep the council small and use low effort by default.

## Prepare the review

- Take the question and intended outcome from the user's request. For an implementation audit, verify known in-scope issues and resolve authorized fixes before handing off the current implementation. If the user is exploring replacements, review the options directly.
- Build a compact packet with the request, deployment and threat context (mobile/watch sidecar constraints, offline/low-connectivity assumptions, permissions, user vs. external input), constraints, changed files or plans, and relevant verification. Name the affected modules (Flutter packages, `app/`, `wear/`, `docs/`) and run only the relevant checks (`flutter analyze`, `flutter test`, or `./gradlew` tasks). For UI, include actual screenshots when supported or describe the visible state, viewport/watch shape, and interaction evidence.
- Use [Independent Fix Review](../independent-fix-review/SKILL.md) when the job specifically calls for validating fixes with separate briefed and blind reviewers.

## Run the council

1. Start the requested reviewers independently in fresh contexts at low reasoning effort (matching [reviewers.md](references/reviewers.md) in both Orca and T3 Code). Give each the same review question and stable, scoped diff packet. Keep peer responses out of the first pass. All delegates review read-only.
2. Ask for prioritized, evidence-backed findings grounded in realistic inputs and deployment context, plus a concise recommendation. For code reviews, also request a score out of ten. Verify findings against source and checks while other reviews run. Keep the review snapshot stable.
3. Reconcile feedback, including material disagreements, and filter out theoretical edge cases excluded by the deployment context. If implementation is authorized, fix confirmed in-scope issues and verify them with fast project tests and static analysis (`flutter analyze`, `flutter test`, or Gradle unit tests), deferring full device/integration builds to a single pre-push run. Use a single fresh delta reviewer only for material behaviour fixes, and stay within a two-round default budget unless the user asks for another round.

## Report

Summarize the recommendation, significant findings and disagreements, what was verified, and what remains unresolved. Name the reviewers that actually ran. For code reviews, include the real scores by round and mark an omitted score as `no score`. Report in the conversation by default. Update an existing PR description with a Council review section only when the user authorizes that update.
