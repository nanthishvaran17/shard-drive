<div align="center">

<img src="docs/assets/shard-drive-banner.svg" alt="ShardDrive Apple-Style White Architecture Banner" width="100%" />

<br/><br/>

[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-007AFF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Android](https://img.shields.io/badge/Android-API%2026%E2%80%9335-34C759?style=flat-square&logo=android&logoColor=white)](https://developer.android.com/)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-5856D6?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Google Drive API](https://img.shields.io/badge/Google%20Drive-API%20v3-FF9500?style=flat-square&logo=googledrive&logoColor=white)](https://developers.google.com/drive)
[![Room DB](https://img.shields.io/badge/Room-SQLite%20v2-30B0C7?style=flat-square)](https://developer.android.com/training/data-storage/room)
[![WorkManager](https://img.shields.io/badge/WorkManager-Resumable-AF52DE?style=flat-square)](https://developer.android.com/topic/libraries/architecture/workmanager)

<h3>Pool multiple Google Drive accounts into one unified virtual filesystem on Android.</h3>

<p>
  <b>ShardDrive</b> (app name <code>DrivePool</code>, package <code>com.drivepool.app</code>) aggregates free storage across all your connected Google Drive accounts, exposes them in a single Material 3 file explorer, and automatically splits oversized files into byte-range shards across accounts when no single Drive can hold them.
</p>

[How Sharding Works](#how-file-sharding--pooling-works) •
[Architecture](#system-architecture) •
[Transfer Flow](#resumable-upload--reassembly-flow) •
[Database Schema](#local-room-schema) •
[Getting Started](#getting-started)

</div>

---

## Why ShardDrive?

| Capability | Standard Cloud Drive App | ShardDrive (`DrivePool`) |
| :--- | :--- | :--- |
| **Multi-Account Quota** | Siloed per account (15 GB each) | **Unified virtual pool** combining all linked Drives |
| **Oversized Files** | Fails if a file exceeds one account's free space | **`ChunkPlanner`** splits files into byte-range shards across accounts |
| **Interrupted Transfers** | Often restarts large uploads from zero | **2 MB slice resumable uploads** with `308 Resume Incomplete` recovery |
| **Credential Security** | Plain/manual token handling | **Android Keystore (`AES-256-GCM`)** via `EncryptedSharedPreferences` |
| **Remote Visibility** | Proprietary blobs hard to inspect | Organized inside a visible `DrivePool` folder in each Google Drive |
| **Media Sync** | Separate per account | **Background `PhotoBackupWorker`** with Wi-Fi / charging constraints & SHA-256 tracking |

---

## How File Sharding & Pooling Works

When you upload a file, **`ChunkPlanner`** evaluates every active connected account (keeping a **5 MB safety buffer** per Drive) and picks the optimal strategy:

```mermaid
flowchart LR
    A["Local File\n(e.g. Video / Archive)"] --> B{"ChunkPlanner\n(5 MB safety buffer)"}

    B -->|"Single active account\nhas enough free space"| C["SingleAccount Plan\nPick largest eligible Drive"]
    B -->|"No single account fits,\nbut combined pool >= file size"| D["MultiAccountSplit Plan\nSlice into >= 1 MB byte-range chunks"]
    B -->|"Combined usable space\n< file size"| E["InsufficientPoolSpace\nClear error before upload"]

    C --> F["AccountDriveClient\n2 MB Resumable Slices"]
    D --> G["Account A: Offset 0..N\nAccount B: Offset N..M\nAccount C: Offset M..End"]

    F --> H[("Room Virtual Index\nVirtualFile + FilePlacement")]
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

## System Architecture

ShardDrive follows a clean layered Android architecture powered by **Jetpack Compose**, **Room**, **WorkManager**, and **Retrofit / OkHttp**:

```mermaid
flowchart TB
    subgraph UI["Presentation Layer — Jetpack Compose & Material 3"]
        NAV["DrivePoolNavHost"]
        F["FilesScreen\nVirtual Tree & Actions"]
        B["BackupScreen\nFolder & Media Sync"]
        T["TransfersScreen\nLive Jobs & Retries"]
        A["AccountsScreen\nOAuth & Pool Quotas"]
        P["FilePreviewScreen\nReassembled File Viewer"]
        NAV --> F & B & T & A & P
    end

    subgraph DOMAIN["Domain & Repository Layer"]
        REPO["StoragePoolRepository & AccountRepository"]
        AP["AccountPicker\n(5 MB buffer)"]
        CP["ChunkPlanner\n(>= 1 MB shards)"]
        CS["ChecksumUtil\n(SHA-256)"]
        REPO --> AP & CP & CS
    end

    subgraph WORK["Background Execution — WorkManager"]
        UW["UploadTransferWorker\nForeground progress + retry"]
        DW["DownloadTransferWorker\nMulti-shard reassembly"]
        PW["PhotoBackupWorker\nIncremental media scan"]
        TS["TransferScheduler"]
        TS --> UW & DW & PW
    end

    subgraph DATA["Data, Security & Remote Layer"]
        DB[("DrivePoolDatabase\nRoom v2")]
        VAULT["KeystoreTokenVault\nAES-256-GCM"]
        OAUTH["GoogleOAuthManager\nAppAuth OAuth 2.0"]
        CLIENT["AccountDriveClient\nDrive API v3 (2 MB slices)"]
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

## Resumable Upload & Reassembly Flow

Every chunk upload tracks its Google Drive resumable session URI in Room (`TransferJobEntity`), so network drops or rate limits resume from the last committed byte instead of starting over:

```mermaid
sequenceDiagram
    actor User
    participant Worker as UploadTransferWorker
    participant Planner as ChunkPlanner
    participant Drive as Google Drive API v3
    participant DB as Room (DrivePoolDatabase)

    User->>Worker: Pick file or trigger PhotoBackupWorker
    Worker->>DB: Load active AccountEntity quotas
    Worker->>Planner: planUpload(accounts, fileSizeBytes)
    Planner-->>Worker: SingleAccount or MultiAccountSplit(chunks)

    loop For each ChunkAssignment (offset, length)
        Worker->>Drive: Start or resume uploadByteRangeResumable (2 MB slices)
        alt Network drop / 308 Resume Incomplete
            Drive-->>Worker: 308 + Range committed offset
            Worker->>DB: Persist activeSessionUri & bytesTransferred
            Worker->>Drive: Resume from last committed byte
        end
        Drive-->>Worker: 200 OK (DriveFileDto inside DrivePool folder)
        Worker->>DB: Save FilePlacementEntity (chunkIndex, offset, length, driveFileId)
    end

    Worker->>DB: Commit VirtualFileEntity + SHA-256 checksum
    Note over User,DB: On download, DownloadTransferWorker fetches shards in chunkIndex order & reassembles the exact file.
```

---

## Local Room Schema

`DrivePoolDatabase` (`version = 2`, `exportSchema = true`) persists the entire unified filesystem and resumable transfer state locally:

| Entity | Purpose |
| :--- | :--- |
| `AccountEntity` | Linked Google accounts, total/used/free storage quota, status, and root `DrivePool` folder ID |
| `VirtualFolderEntity` | Unified virtual directory hierarchy independent of physical Drive accounts |
| `VirtualFileEntity` | Logical file metadata (name, MIME type, total byte size, SHA-256 checksum) |
| `FilePlacementEntity` | Maps each file's byte-range shard (`chunkIndex`, `offsetBytes`, `lengthBytes`) to its remote `accountId` & `driveFileId` |
| `TransferJobEntity` | Tracks active/paused/failed uploads & downloads, `activeSessionUri`, and byte progress |
| `BackupFolderEntity` | User-selected local folders (`DocumentFile` tree URIs) monitored for backup |
| `BackedUpMediaEntity` | Deduplication index (`sizeBytes`, `lastModified`, `sha256Checksum`) to skip already backed-up media |

---

## Tech Stack

- **Language & UI:** Kotlin `2.0.21`, Jetpack Compose (BOM `2024.11.00`), Material 3, Navigation Compose, Coil
- **Local Persistence & Background:** Room `2.6.1`, WorkManager `2.10.0`, AndroidX Security Crypto, DocumentFile
- **Networking & Auth:** Retrofit `2.11.0`, OkHttp `4.12.0`, Kotlinx Serialization `1.7.3`, AppAuth `0.11.1`
- **Testing:** JUnit 4, Robolectric `4.13`, AndroidX Room Testing, Kotlinx Coroutines Test, Google Truth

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
2. **Add your OAuth Client ID** to `local.properties` (already ignored by `.gitignore`) or export it as an environment variable:
   ```properties
   GOOGLE_OAUTH_CLIENT_ID=1234567890-xxxx.apps.googleusercontent.com
   ```
   > Gradle automatically configures `appAuthRedirectScheme` and `OAUTH_REDIRECT_URI` from `GOOGLE_OAUTH_CLIENT_ID` at build time.
3. **Build & run unit tests:**
   ```bash
   ./gradlew assembleDebug
   ./gradlew testDebugUnitTest
   ```
   Unit tests verify `AccountPickerTest`, `ChunkPlannerTest`, and `VirtualTreeIndexTest` using Robolectric & Truth.
