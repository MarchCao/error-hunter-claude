# C2 product review follow-up (review only)

Goal: lower parent entry friction, reduce child operations, improve reliable evidence of learning. Freeze standalone learning module; textbook lookup remains optional support for errors.

Implemented:
- Narrow exact-decimal comparison for one-operation, unit-free arithmetic with a confirmed numeric reference. Repository rejects positive self-reports for mismatched answers; hint/answer exposure and existing schedule rules remain authoritative.
- Numeric keyboard and guided daily start/next flow, with a bounded session and feedback before continuing. Non-numeric/ambiguous tasks still use existing manual self-report; do not represent these as verified automatic grading.
- Curated knowledge-node cues, exposed only after recording hint use. No raw AI/parent notes, reference answer or original image in the hint. No multi-level or dynamically inferred diagnosis yet.
- Collapse duplicated AI analysis details, keep discrepancies and warnings visible, pin confirmation button, simplify home and make next-entry action visible in error book. Existing confirmation gates and consent unchanged.

Not implemented: automatic full-page split, standalone learning, exact error-cause clustering, variant generation, adaptive PDF packing, batch entry, fully redesigned compact verification card, parent grading workflow for ambiguous answers, custom math keypad, per-error multi-level hints. Do not treat repeated exact-question success as evidence of transfer.

Test gate: compile and execute relevant unit, Room/repository, Compose, Android 7/14 suites; inspect small screen, IME, large fonts, manual and AI workflows, consent, restart and child answer exposure. Measure real user timing separately. No APK release or production change in review step.
