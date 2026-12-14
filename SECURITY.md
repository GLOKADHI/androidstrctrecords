# StrictRecords — Security & Secret Handling

## Core Security Principles

1. **Zero Secrets in Git**: Never commit API keys, Firebase Admin service account JSONs, Supabase service-role keys, Android signing keystores, `.env` files, or real Admin Revocation PINs to the repository.
2. **Least Privilege by Runtime**:
   - **Client apps (`android/`, `windows/`, `admin/src/`)** may only receive public/publishable configuration (e.g., Firebase web config or `SUPABASE_PUBLISHABLE_KEY`).
   - **Server runtimes (`admin/api/` on Vercel, Cloud Functions)** hold privileged credentials (`FIREBASE_SERVICE_ACCOUNT_JSON`, `SUPABASE_SERVICE_ROLE_KEY`, `ADMIN_REVOCATION_PIN`).
3. **Server-Side Enforcement**:
   - **Admin Revocation PIN** verification MUST execute server-side in `admin/api/` using environment variables—never in client-side JavaScript or Android/Windows source.
   - **Firestore Security Rules (`firestore.rules`)** enforce workspace ownership, membership, append-only `points_transactions` (`pointsDelta >= 0`, no deletes), and evidence path-traversal checks.

## Where Secrets Live

| Environment | Secret Store | Examples |
| --- | --- | --- |
| **Antigravity Remote Agents** | **Antigravity Network Secrets** | Test/CI tokens, Firebase Admin credentials for server-side checks |
| **Admin Portal (Production & Preview)** | **Vercel Environment Variables** | `FIREBASE_SERVICE_ACCOUNT_JSON`, `ADMIN_REVOCATION_PIN`, `SUPABASE_SERVICE_ROLE_KEY` |
| **Local Development** | Uncommitted `~/.gradle/gradle.properties` or local `.env` (gitignored) | Local build/dev overrides only |

## Secret Hygiene Checklist Before Every Push

- Run `git status` and `git diff --cached` to confirm no `.env`, `*.jks`, `*.keystore`, `*service-account*.json`, or credential dumps are staged.
- Verify `.env.example` contains only placeholder or non-privileged publishable keys—never `SUPABASE_SERVICE_ROLE_KEY` or private keys.
- If a secret is ever exposed in a commit or log, **rotate it immediately** in Firebase / Supabase / Vercel and purge it from history rather than merely deleting it in a follow-up commit.

## Reporting & Remediation

- Treat any bypass of `firestore.rules`, client-side PIN exposure, or negative point delta (`pointsDelta < 0`) as a high-severity security/integrity defect and fix it before deploying.
