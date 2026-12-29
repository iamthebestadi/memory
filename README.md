# Memory

A private, offline photo and video gallery for Android 11 and above, with a hidden encrypted vault.
Package: `com.symbiux.memory`. No internet permission, no accounts, no ads, no tracking.

> **First version, not yet proven on a real phone.** Use the TEST app and copies of photos first. See `PROGRESS.md`.

## Make the app with GitHub (no computer tools needed)

### 1. Upload
1. On github.com, create a new repository named `Memory`. Choose **Private**.
2. Unzip this project. On the repository page choose **Add file, Upload files**, then drag in **everything inside** the folder, including the hidden `.github` folder. Press **Commit changes**.
   GitHub accepts 100 files at a time. If it complains, upload the `app` folder first and the rest after that.
   If your computer hides it: Windows Explorer, View, Show, Hidden items. On a Mac press Cmd + Shift + dot.
3. If `.github` did not upload, choose **Add file, Create new file**, type `.github/workflows/build.yml` as the name and paste the contents of that file. Do the same for the other two.

### 2. Get the TEST app
1. Open the **Actions** tab. "Build the app" starts by itself and takes about 10 minutes.
2. Open the finished run and download **Memory-app** at the bottom. Unzip it and install the APK on your phone.
3. The TEST app is called "Memory Test". It is separate from the real app. Each TEST build has a new signature, so remove the old one before installing the next.

### 3. Set up your signing key, once, before real use
1. Actions tab, **Create my signing key (once)**, Run workflow. Download the result within one day.
2. Keep that folder in two safe places. **Without it you can never update the app, and reinstalling deletes the vault.**
3. Repository Settings, Secrets and variables, Actions, New repository secret. Add two:
   - `MEMORY_KEYSTORE_BASE64`: paste the text from `MEMORY_KEYSTORE_BASE64.txt`
   - `MEMORY_KEYSTORE_PASSWORD`: paste the text from `MEMORY_KEYSTORE_PASSWORD.txt`
4. Run "Build the app" again. It now makes the real `Memory-….apk`. Later versions install over it and keep your data.

### If a build fails
Open the red step, copy the last 40 lines and give them to your coding tool.

## Other buttons in Actions
- **Test on a virtual phone:** opens the screens on Android 11 and 14 and saves pictures of them.

## On your own computer instead
Open the folder in Android Studio and press Run.

## What is inside
| File | What it does |
|---|---|
| `Seal.kt` | All encryption, PIN protection, recovery code, transfer and backup format |
| `Keys.kt` | Keys in the phone's secure hardware, fingerprint, waiting after wrong PINs |
| `Db.kt`, `Library.kt` | Encrypted database, reading photos, locking and restoring files safely |
| `Home.kt`, `GridView.kt`, `Viewer.kt` | Photos, albums, selecting, opening and playing |
| `Locks.kt` | PIN screens and the vault |
| `Backup.kt`, `PhoneShare.kt`, `Jobs.kt` | Backup, phone to phone sharing, background work |
| `Tools.kt`, `Smart.kt` | Duplicates, poor photos, events, Trash |
| `PhotoEditor.kt`, `VideoEditor.kt`, `Eraser.kt` | Editors |
| `Pages.kt`, `Ui.kt` | Settings, guide, About, colours and building blocks |
