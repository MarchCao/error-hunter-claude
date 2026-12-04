# C3 whole-page AI: owner-controlled deployment

Status: Worker code 2e42e0f0dabf144d4f58d7f4502bb073f2a0cab0 passed contract and bundle checks in run 47247640497. This runbook is not a production deployment authorization. Current public version is repair-3; page route returns 404. Android test APK 051fb691 is already published and does not need rebuilding just to enable the route.

## Before production changes
- Use the owner's trusted computer or separately authorized private deployment environment. Never put Cloudflare, provider or owner credentials into the public repository, chat, logs, or artifacts. Use only the errorhunter-ai Worker; do not touch the bypy vault or Practice Pages.
- Verify the exact account, current deployment/version ID, custom domain ai.haicechina.com, current BUDGET binding and FamilyAI SQLite Durable Object, existing migration tag, and name family-budget-v1. Record names and IDs only, not secrets. Stop if any differs from the reviewed config.
- Check existing nonsecret flags REAL_ANALYSIS_ENABLED and PRICING_CONFIRMED; both are currently reported true by /health. Owner must confirm preservation of existing pricing and paid analysis settings. Check budget/region/retention prerequisites from production-ai-security.md.
- Check current device status with the existing app's free connection check. Never generate or rotate an existing device token just to deploy.
- Confirm dashboard settings including domain routes and observability match the desired deployment. Do not accept an unexpected Wrangler reconciliation or migration prompt. No namespace or class lifecycle changes.

## Stage A: deploy reviewed code, keep page disabled
Check out exact reviewed Worker source commit 2e42e0f0dabf144d4f58d7f4502bb073f2a0cab0 from MarchCao/error-hunter-claude in a clean worktree; cd cloud-ai. Node 22, uv Python 3.13. Run tests and dry run as in preflight. On the authorized machine only, use uv run --python 3.13 pywrangler deploy with --keep-vars and explicit reviewed nonsecret flags. The repository config deliberately defaults the two billing flags to false; do not blindly deploy those defaults. Wrangler --var overrides config values; use the verified existing values only after owner confirmation, with PAGE_ANALYSIS_ENABLED:false. Do not pass secret values on the command line. Review route/binding differences before confirming. If the tool flags cannot be confirmed, stop.
- Check /health returns runtime_revision c3-page-ai-1, status ready, page_analysis_enabled false. No claim of live provider verification.
- Anonymous POST /v1/analyze should be 401 and page route should be 404. Existing authorized device's free status check should remain active.
- If any regression, stop. Roll back using the recorded prior Worker version in the dashboard if available; verify routes and flags again. Rollback is code/config rollback, not a rollback of Durable Object data.

## Stage B: explicit family pilot
Only after Stage A passes and the owner confirms a bounded paid synthetic test, enable PAGE_ANALYSIS_ENABLED=true on this Worker; leave the other flags, secrets and bindings unchanged. Verify /health reports page_analysis_enabled true, anonymous page POST returns 401. Existing app requires no new credentials.
- Run `python tools/page_acceptance.py generate /tmp/eh-page` from cloud-ai using Pillow and DejaVu Sans. This generates an 8-question, two-column JPEG and expected.json; four are wrong and four are correct. One wrong question includes a red correction.
- Use the existing authorized family app or separately authorized trusted test client to submit the synthetic JPEG exactly once to /v1/analyze-page. No student images. Use a fresh request UUID; do not auto retry. Keep the actual response locally; never log credentials or publish real student content.
- For a trusted client response envelope, run `python tools/page_acceptance.py score /tmp/eh-page/expected.json response.json`. Require 4/4 wrong questions detected, zero correct questions or duplicates, independent boxes, correct original and expected answers, matching stems, no rejected items, explicit parent review. This is a strict first synthetic baseline, not a statistically validated accuracy rate.
- Also verify the Android app shows four independent candidate crops, preserves original evidence, saves selected drafts without automatic confirmation, and correctly handles unrecognized knowledge nodes. A correct final answer with an independent wrong work step still needs manual review.
- On failure, disable only the page flag and diagnose. Retain single-question capability, original device authorization, and budget records. No repeated billable attempts without approval.

References: https://developers.cloudflare.com/workers/wrangler/commands/workers/ and https://developers.cloudflare.com/workers/versions-and-deployments/rollbacks/.
