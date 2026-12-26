# ShardDrive

**Pool multiple Google Drive accounts into one unified virtual filesystem on Android.**

ShardDrive (package `com.drivepool.app`, app name `DrivePool`) aggregates free storage quota across multiple connected Google Drive accounts and presents them through a single Material 3 file browser. When a file is too large for any single account, it automatically splits the file into byte-range chunks across multiple accounts and reassembles them transparently on download.

## Key Features

- **Unified Virtual Filesystem:** Browse folders and files across all connected Google Drive accounts from one tree (`Room`-backed metadata index with virtual folders, files, and chunk placements).
- **Smart Single-Account & Multi-Account Chunking:** `AccountPicker` and `ChunkPlanner` prefer a single account that can fit the file (with a 5 MB safety buffer) and automatically fall back to splitting files into byte-range chunks (`>= 1 MB`) across multiple accounts when needed.
- **Resumable Slice Uploads:** Uses Google Drive API v3 resumable upload sessions in 2 MB slices with `308 Resume Incomplete` offset recovery via `WorkManager`.
- **Encrypted OAuth Token Vault:** Connects multiple Google accounts via AppAuth OAuth 2.0 and encrypts access/refresh tokens locally with Android Keystore (`AES-256-GCM` via `EncryptedSharedPreferences`).
- **Automated Folder & Photo Backup:** Background `PhotoBackupWorker` syncs selected folders with checksum tracking (`ChecksumUtil`) and transfer progress notifications.
- **Organized Remote Storage:** Stores uploaded payloads inside a visible `DrivePool` folder in each linked Google Drive account so data remains accessible directly in Google Drive.

## Tech Stack

- **Language & UI:** Kotlin 2.0, Jetpack Compose, Material 3, Navigation Compose, Coil
- **Local Persistence & Background:** Room (with exported schemas), WorkManager, AndroidX Security Crypto, DocumentFile
- **Networking & Auth:** Retrofit, OkHttp, Kotlinx Serialization, AppAuth (`net.openid:appauth`)
- **Testing:** JUnit 4, Robolectric, AndroidX Room Testing, Kotlinx Coroutines Test, Truth

## Setup

1. Clone this repository and open it in Android Studio (AGP `8.7.3`, `compileSdk 35`, `minSdk 26`).
2. Create an Android OAuth 2.0 Client ID in Google Cloud Console with the Google Drive API enabled.
3. Add your client ID to `local.properties` (excluded from Git) or set the `GOOGLE_OAUTH_CLIENT_ID` environment variable:
   ```properties
   GOOGLE_OAUTH_CLIENT_ID=1234567890-xxxx.apps.googleusercontent.com
   ```
4. Build and run on an Android device or emulator (`./gradlew assembleDebug` or `./gradlew testDebugUnitTest`).
