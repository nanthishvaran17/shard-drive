<div align="center">

<img src="docs/assets/shard-drive-apple-hero.svg" alt="ShardDrive iOS-Inspired White Architecture Banner" width="100%" />

<br/><br/>

[![Release](https://img.shields.io/badge/Release-v2.0.0-0C66E4?style=flat-square)](https://github.com/nanthishvaran17/shard-drive/releases/tag/v2.0.0)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-007AFF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Android](https://img.shields.io/badge/Android-API%2026%E2%80%9335-34C759?style=flat-square&logo=android&logoColor=white)](https://developer.android.com/)
[![Compose](https://img.shields.io/badge/Compose-Material%203-5856D6?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Drive API](https://img.shields.io/badge/Drive%20API-v3-FF9500?style=flat-square&logo=googledrive&logoColor=white)](https://developers.google.com/drive)
[![Tests](https://img.shields.io/badge/Tests-28%20Passing-0C831F?style=flat-square)](#getting-started)
[![License: MIT](https://img.shields.io/badge/License-MIT-1D1D1F?style=flat-square)](LICENSE)

<h3>Pool multiple Google Drive accounts into one unified virtual filesystem on Android.</h3>

<p>
  <b>ShardDrive</b> (app name <code>DrivePool</code>, package <code>com.drivepool.app</code>) unifies free storage across all your connected Google Drive accounts into a clean Material 3 file explorer — with automatic byte-range sharding, 308 resumable slice &amp; multi-chunk checkpoint recovery, Drive auto-sync, multi-copy redundancy, smart rebalancing, and Keystore-backed security.
</p>

[Core Capabilities](#core-capabilities) •
[Sharding & Pooling](#how-file-sharding--pooling-works) •
[Transfer Pipeline](#resumable-upload--reassembly-flow) •
[Architecture](#system-architecture) •
[Schema](#local-room-schema) •
[Setup](#getting-started)

</div>

---

## Core Capabilities

| Feature | How ShardDrive Handles It |
| :--- | :--- |
| **Unified Virtual Filesystem** | Browse, create folders, rename, move, sort (`Name`, `Newest`, `Largest`), preview, share, and delete (with explicit confirmation) across all linked Drives backed by **Room v3**. |
| **Global Search & Type Filters** | Search across every connected account by filename and filter by `Images`, `Videos`, `Audio`, `PDF`, or `Text` (`FilesScreen`). |
| **Auto Drive Sync & Discovery** | **`syncFilesFromConnectedDrives()`** imports existing visible files from each account's `DrivePool/` folder and reconstructs split `.drivepool-manifest.json` archives automatically. |
| **Smart Byte-Range Sharding** | **`ChunkPlanner`** keeps a 5 MB safety buffer per Drive, picks the account with the most free space for normal files, and splits oversized files (`>= 1 MB` chunks) across multiple accounts. |
| **Resumable 2 MB Slice & Checkpoint Engine** | **`AccountDriveClient`** & **`UploadTransferWorker`** persist `activeSessionUri` and `checkpointJson` in Room to recover from `308 Resume Incomplete`, skip already-committed shards, and handle 0-byte uploads cleanly. |
| **Multi-Copy Redundancy & Failover** | **`RedundancyPlanner`** replicates important files across **1×, 2×, or 3×** distinct active accounts with automatic download failover if an account is offline or signed out. |
| **85% Low-Space Pool Alert** | **`StorageMeterCard`** and **`TransferNotificationHelper`** alert you when combined pool utilization reaches or exceeds 85%. |
| **Smart Pool Rebalancing** | **`RebalancePlanner`** & **`RebalanceWorker`** move single-copy files between accounts (on Wi-Fi + charging) to keep fill ratios balanced. |
| **Duplicate Finder (`ToolsScreen`)** | Groups files with identical SHA-256 checksums (`DuplicateGroup`) and provides a safe checkbox review screen before deleting any copy. |
| **Portable Pool Index Backup** | Export and restore the entire virtual folder, file, and shard-placement index as portable JSON (`exportPoolIndexJson` / `importPoolIndexJson`) via `ToolsScreen`. |
| **Biometric + PIN App Lock** | **`AppLockManager`** & **`LockScreen`** protect the app with AndroidX Biometric unlock and a 4–6 digit PIN stored as a salted SHA-256 hash inside Keystore-encrypted prefs. |
| **Keystore OAuth 2.0 Vault** | **`KeystoreTokenVault`** secures AppAuth PKCE access & refresh tokens per account locally with **Android Keystore (`AES-256-GCM`)**; passwords are never stored. |
| **Automated Media Backup** | **`PhotoBackupWorker`** scans selected phone folders with Wi-Fi-only / charging-only constraints, active-upload deduplication, and SHA-256 tracking (`BackedUpMediaEntity`). |

---

## Why ShardDrive?

| Capability | Standard Cloud Drive App | ShardDrive (`DrivePool`) |
| :--- | :--- | :--- |
| **Multi-Account Quota** | Siloed per account (15 GB each) | **Unified virtual pool** combining all linked Drives |
| **Oversized Files** | Fails if a file exceeds one account's free space | **`ChunkPlanner`** splits files into byte-range shards across accounts |
| **Interrupted Transfers** | Restarts large uploads from zero | **2 MB slice resumable uploads** + **multi-chunk checkpoints** (`308 Resume Incomplete`) |
| **Data Durability** | Single-account copy only | **Configurable 1×–3× redundancy** + **smart rebalancing** + **portable JSON index backup** |
| **App & Token Security** | Basic token storage | **Keystore AES-256-GCM** + **Biometric & Salted-PIN App Lock** + **`dataExtractionRules`** |
| **Remote Visibility** | Proprietary blobs hard to inspect | Cleanly organized inside a visible `DrivePool/` folder in each Google Drive |

---

## How File Sharding & Pooling Works

When a file is queued for upload, **`ChunkPlanner`** evaluates every active account (reserving a **5 MB safety buffer**) and selects the optimal placement plan:

```mermaid
flowchart LR
    A["Local File<br/>Video or Archive"] --> B{"ChunkPlanner<br/>5 MB Safety Buffer"}

    B -->|"Single account fits"| C["SingleAccount Plan<br/>Pick largest eligible Drive"]
    B -->|"Pool fits combined"| D["MultiAccountSplit Plan<br/>Slice into >= 1 MB shards"]
    B -->|"Pool space too low"| E["InsufficientPoolSpace<br/>Fail fast before upload"]

    C --> F["AccountDriveClient<br/>2 MB Resumable Slices"]
    D --> G["Drive A: 0..N<br/>Drive B: N..M<br/>Drive C: M..End"]

    F --> H[("Room Virtual Index<br/>VirtualFile + Placement")]
    G --> H

    style A fill:#FFFFFF,stroke:#D2D2D7,color:#1D1D1F
    style B fill:#E8F2FF,stroke:#007AFF,color:#004085
    style C fill:#E9FBF0,stroke:#34C759,color:#14532D
    style D fill:#EEEEFF,stroke:#5856D6,color:#312E81
    style E fill:#FFF0F0,stroke:#FF3B30,color:#7F1D1D
    style F fill:#F5F5F7,stroke:#D2D2D7,color:#1D1D1F
    style G fill:#F5F5F7,stroke:#D2D2D7,color:#1D1D1F
    style H fill:#FFFFFF,stroke:#007AFF,color:#1D1D1F
```

---

## Resumable Upload & Reassembly Flow

Every upload tracks its Google Drive resumable session URI and completed chunk placements in Room (`TransferJobEntity`), so network drops or rate limits resume from the last committed byte and skip already-uploaded chunks:

<div align="center">
  <img src="docs/assets/shard-drive-transfer-flow.svg" alt="ShardDrive Resumable Upload and Reassembly Pipeline" width="100%" />
</div>

---

## System Architecture

ShardDrive follows a clean layered Android architecture powered by **Jetpack Compose**, **Room**, **WorkManager**, and **Retrofit / OkHttp**:

```mermaid
flowchart TB
    subgraph UI["Presentation Layer — Jetpack Compose & Material 3"]
        NAV["DrivePoolNavHost"]
        F["FilesScreen"]
        B["BackupScreen"]
        T["TransfersScreen"]
        TL["ToolsScreen"]
        A["AccountsScreen"]
        P["FilePreviewScreen"]
        L["LockScreen"]
        NAV --> F & B & T & TL & A & P & L
    end

    subgraph DOMAIN["Domain & Planning Layer"]
        REPO["StoragePoolRepository & AccountRepository"]
        AP["AccountPicker"]
        CP["ChunkPlanner"]
        RP["RedundancyPlanner"]
        RB["RebalancePlanner"]
        CS["ChecksumUtil SHA-256"]
        REPO --> AP & CP & RP & RB & CS
    end

    subgraph WORK["Background Execution — WorkManager"]
        UW["UploadTransferWorker"]
        DW["DownloadTransferWorker"]
        PW["PhotoBackupWorker"]
        RW["RebalanceWorker"]
        TS["TransferScheduler"]
        TS --> UW & DW & PW & RW
    end

    subgraph DATA["Data, Security & Remote Layer"]
        DB[("DrivePoolDatabase Room v3")]
        VAULT["KeystoreTokenVault AES-256-GCM"]
        LOCK["AppLockManager PIN & Biometric"]
        OAUTH["GoogleOAuthManager AppAuth"]
        CLIENT["AccountDriveClient Drive API v3"]
        OAUTH --> VAULT
    end

    UI --> DOMAIN
    UI --> TS
    WORK --> DOMAIN
    DOMAIN --> DATA

    style UI fill:#F5F5F7,stroke:#E5E5EA,color:#1D1D1F
    style DOMAIN fill:#F2F8FF,stroke:#B6D7FF,color:#1D1D1F
    style WORK fill:#F4FBF6,stroke:#B7EBC9,color:#1D1D1F
    style DATA fill:#F5F5FF,stroke:#D1D0FA,color:#1D1D1F
```

---

## Local Room Schema

`DrivePoolDatabase` (`version = 3`, `exportSchema = true`) persists the entire unified filesystem and resumable transfer state locally:

| Entity | Purpose |
| :--- | :--- |
| `AccountEntity` | Linked Google accounts, total/used/free storage quota, status (`ACTIVE`, `NEEDS_REAUTH`, `OFFLINE`, `QUOTA_FULL`), and root `DrivePool` folder ID |
| `VirtualFolderEntity` | Unified virtual directory hierarchy independent of physical Drive accounts |
| `VirtualFileEntity` | Logical file metadata (name, virtual path, MIME type, total byte size, SHA-256 checksum, `isChunked`, `redundancyCopies`) |
| `FilePlacementEntity` | Maps each file shard (`chunkIndex`, `chunkSize`, `chunkChecksum`, `copyIndex`) to its remote `accountId` & `driveFileId` |
| `TransferJobEntity` | Tracks active/paused/failed uploads & downloads, `activeSessionUri`, `checkpointJson`, and live `bytesTransferred` progress |
| `BackupFolderEntity` | User-selected local folders (`DocumentFile` tree URIs) monitored for backup |
| `BackedUpMediaEntity` | Deduplication index (`sizeBytes`, `lastModified`, `sha256Checksum`) to skip already backed-up media |

---

## Tech Stack

- **Language & UI:** Kotlin `2.0.21`, Jetpack Compose (BOM `2024.11.00`), Material 3 (`DrivePoolTypography` + light/dark `DrivePoolTheme`), Navigation Compose, Coil
- **Local Persistence & Background:** Room `2.6.1` (Schema `v3`), WorkManager `2.10.0`, AndroidX Biometric `1.1.0`, AndroidX Security Crypto, DocumentFile `1.0.1`
- **Networking & Auth:** Retrofit `2.11.0`, OkHttp `4.12.0`, Kotlinx Serialization `1.7.3`, AppAuth `0.11.1`
- **Testing:** JUnit 4, Robolectric `4.13`, AndroidX Room Testing, OkHttp MockWebServer `4.12.0`, Kotlinx Coroutines Test, Google Truth

---

## Getting Started

### Prerequisites
- Android Studio (AGP `8.7.3`, `compileSdk 35`, `minSdk 26`, JDK `17`)
- A Google Cloud project with the **Google Drive API** enabled and an **Android OAuth 2.0 Client ID**

### Configuration
1. **Clone the repository:**
   ```bash
   git clone https://github.com/nanthishvaran17/shard-drive.git
   cd shard-drive
   ```
2. **Configure Google OAuth 2.0:**
   - Enable the **Google Drive API** in Google Cloud Console.
   - Under **OAuth consent screen**, add `https://www.googleapis.com/auth/drive.file` and list every Gmail account you want to pool under **Test users** (in Testing mode, up to 100 test users are supported and refresh tokens expire every 7 days unless verified & published).
   - Create an **Android** OAuth Client ID for package `com.drivepool.app` and your debug/release SHA-1 (the **Accounts** screen's Help card displays your app's exact runtime SHA-1 via `AppSignatureUtil` with one-tap copy).
3. **Add your OAuth Client ID** to `local.properties` (ignored by `.gitignore`) or export `GOOGLE_OAUTH_CLIENT_ID`:
   ```properties
   GOOGLE_OAUTH_CLIENT_ID=1234567890-xxxx.apps.googleusercontent.com
   ```
   > Gradle automatically configures `appAuthRedirectScheme` and `OAUTH_REDIRECT_URI` from `GOOGLE_OAUTH_CLIENT_ID` at build time.
4. **Build, lint & run all 28 tests:**
   ```bash
   ./gradlew testDebugUnitTest assembleDebug lintDebug
   ```
   The test suite covers:
   - `AccountPickerTest` (6 tests)
   - `ChunkPlannerTest` (5 tests)
   - `Phase3PlannersTest` (4 tests)
   - `VirtualTreeIndexTest` (9 tests)
   - `DrivePoolEndToEndTest` (4 end-to-end HTTP `MockWebServer` + Room + `AppLockManager` tests)

---

## License

This project is licensed under the **MIT License** — see the [LICENSE](LICENSE) file for details.

---

<div align="center">

<a href="https://github.com/nanthishvaran17">
  <img src="docs/assets/built-by-nanthish.svg" alt="Built with love by Mr.S.Nanthish" width="680" />
</a>

<br/>

[![Built by Mr.S.Nanthish](https://img.shields.io/badge/Built%20by-Mr.S.Nanthish-007AFF?style=flat-square&logo=github&logoColor=white)](https://github.com/nanthishvaran17)
[![Repo](https://img.shields.io/badge/ShardDrive-Star%20on%20GitHub-1D1D1F?style=flat-square&logo=github&logoColor=white)](https://github.com/nanthishvaran17/shard-drive)

</div>
