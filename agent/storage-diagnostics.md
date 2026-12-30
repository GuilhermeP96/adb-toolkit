# Android Agent: storage diagnostics

Use authenticated GET requests with the `X-Agent-Token` header over a trusted local connection. Responses contain sensitive app and file names. No route deletes files or clears caches.

| Route | Scope |
| --- | --- |
| `/api/storage/analysis` | Data volume capacity, free and user-available bytes, and `usage_access`. Emulated and internal storage are not added together. |
| `/api/apps/storage` | Visible non-system apps, current user, default volume. `total_bytes = app_bytes + data_bytes`; cache is already in data. Shared UIDs and external media can overlap other totals. Failed package lookups appear in `skipped`. |
| `/api/apps/unused?days=30` | Last recorded use before the cutoff (1–365 days), using up to two years of OS history. Missing records go in `unknown`, not the inactive list. |
| `/api/storage/duplicates?folder=Download` | Same-size, SHA-256-matching files within one public folder. Also accepts DCIM, Movies, Pictures, Music and Documents. Paths are relative to the selected folder. |

For app reports enable **Settings → Special app access → Usage access → ADB Toolkit Agent**. Without this grant expect HTTP 403. No root or Python runtime is required. File visibility depends on Android storage permissions. The duplicate scan considers files ≥1 MiB, at most 10,000 entries and 512 MiB of hashing per request. `partial` flags truncation or skipped reads. Concurrent scans return 409. `redundant_bytes` is a logical estimate, not a guarantee of reclaimable physical storage.

## Device smoke test

1. Build the agent with `./gradlew :app:assembleDebug` from `agent/` using JDK 17 and Android SDK 35. Configure an agent token. Verify an unauthenticated request returns 401 and authenticated POST to a report returns 405.
2. Compare analysis with Android storage settings. Toggle usage access and verify both app reports change from 403 to 200. Check totals on one package and ensure applications with missing history are not reported as unused. Verify `days=0` returns 400.
3. In a test Download folder put two identical 2 MiB files and a different file of equal size. Verify only the pair is grouped, all originals remain and `folder=..` returns 400. Repeat with a pair larger than the read budget and check `partial`.
