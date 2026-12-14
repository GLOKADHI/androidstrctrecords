# StrictRecords — Cloud Development Workflow

This workflow is designed for **zero- or low-storage College PCs (10–15 GB free space limit)** by offloading heavy builds, Android SDKs, and multi-file refactors to **browser-based Antigravity Remote Agents** while keeping **GitHub** as the single source of truth.

## 1. Zero/Low-Storage College PC Strategy (10–15 GB Limit)

- **Avoid local heavy toolchains**: Do not install Android Studio, full Android emulators, or large PyInstaller/build caches on a constrained college PC.
- **Keep local disk clean**: If you clone locally for quick edits, use a shallow clone (`git clone --depth 1`) and never keep `.apk`, `build/`, `dist/`, `node_modules/`, or video captures on the local drive.
- **Prefer browser-based execution**: Open Antigravity Remote Agents in the browser to run `admin/` builds, `pytest`, and Android Gradle unit tests (`:app:testDebugUnitTest`) inside cloud containers configured by `.agents/environment.json`.

## 2. Browser-Based Antigravity Remote Agents

1. Connect the GitHub repository in Antigravity Remote Agents.
2. Ensure runtime secrets (see `SECURITY.md`) are configured in **Antigravity Network Secrets**, not in tracked files.
3. Delegate feature work, refactors, and cloud-runnable verification (`npm run build`, `pytest`, `:app:testDebugUnitTest`) to the remote agent.
4. Review diffs and test outputs in the browser before merging.

## 3. GitHub Single-Source-of-Truth Workflow

Every change flows through GitHub so any machine or remote agent can resume seamlessly:

1. **Sync `main`**:
   ```bash
   git checkout main
   git pull origin main
   ```
2. **Create a focused feature branch**:
   ```bash
   git checkout -b feat/<short-topic>
   ```
3. **Verify before committing**:
   - Admin changes: `npm --prefix admin run build`
   - Python changes: `pytest`
   - Android changes: `cd android && ./gradlew :app:testDebugUnitTest` (or `.\gradlew.bat :app:testDebugUnitTest` on Windows)
4. **Commit & push small, secret-free commits**:
   ```bash
   git status
   git add <intended-files>
   git commit -m "feat(<scope>): <concise summary>"
   git push -u origin feat/<short-topic>
   ```
5. **Merge via Pull Request**: Confirm CI / Vercel preview builds pass, then squash-merge into `main` and delete the feature branch.

## 4. Google Drive Strategy for Large Screenshots & Videos

GitHub is for source code and lightweight documentation only. Never commit large binary media, screen recordings, or raw proctoring captures to Git:

- **Store large media in Google Drive**: Upload QA screen recordings, Android device demo videos, high-resolution screenshots, and release APKs to a dedicated Google Drive folder (e.g., `StrictRecords-Media/<YYYY-MM>/<feature-or-pr>/`).
- **Link, don't commit**: Reference the Google Drive share link in Pull Request descriptions or issue comments rather than adding binaries to `evidence/`, `temp_frames/`, or `output/`.
- **Clean up local captures**: Delete temporary local recordings after uploading to Google Drive to stay well under the 10–15 GB College PC storage budget.
