# Production AI operations: manual security boundary

One-time deployment, diagnostics and device-approval workflows were removed from the current cloud branch. The running Worker and Durable Object are not changed by this commit. The credential-free prototype checks remain.

## Before the next production deployment
- Do not put deployment/owner/provider credentials in a public repository's repository-level Actions secrets. Remove them there once the intended private deployment environment is ready. Rotate or revoke old Cloudflare deployment tokens and any credentials suspected of exposure. Do not print or copy raw secrets to source, logs, artifacts or chat.
- Use a private deployment repository and an owner-controlled production environment, with required reviewer approval if supported by the GitHub plan. If protected environment reviewers are unavailable, perform deployment manually on an owner-controlled trusted machine instead.
- Authorize an exact reviewed commit, use a manual trigger only, deny unreviewed refs, pin third-party Actions to audited full commit hashes, and isolate deployment credentials from synthetic tests and live smoke tests.
- Restrict Cloudflare token to the minimum supported account/zone permissions and short TTL; verify whether script-specific scoping is available before assuming isolation. Never use the unrelated Baidu vault token.
- Review current DashScope pricing and explicitly confirm both pricing and paid-analysis settings in the production configuration. Do not silently turn on billing flags in scripts. Keep daily/monthly budget checks and existing device registry.
- Real paid tests must be explicitly authorized and use synthetic images only. No automatic deployment or real calls on branch push. Use the approved owner credential via a secure local procedure for device approvals; do not reintroduce a hardcoded device fingerprint in a public workflow.
- Removing workflow files does not revoke existing repository secrets, historical workflow rerun permissions, or other branches' access. Audit all active workflows/branches and permissions and verify migration independently before considering this security issue closed.

## Verification gates
A new unprivileged branch push has no secret-bearing deployment or paid-call job. Only a separately authorized production operation may deploy. Confirm the Worker still responds and existing devices remain authorized after any future credential rotation. Never rotate the device registry or Baidu vault as part of unrelated deployment cleanup.

## Device enrollment recovery (review-only)
Public pending capacity remains bounded; a full queue can still deny normal enrollment. The owner may explicitly preapprove an out-of-band verified fingerprint using the existing owner-authenticated approval endpoint and JSON `preapprove: true`. This does not bypass the active-device limit or revive revoked devices. Never preapprove fingerprints sent by unknown parties. WAF rate limiting or invitation-based enrollment remains a separate production hardening step.
