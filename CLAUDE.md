# Rules for coding tools
- The owner is not a developer. Explain changes in short, simple words and comments.
- Read `PROGRESS.md` and `SECURITY.md` first. Change only what the task needs.
- Never change the package name `com.symbiux.memory`. Never add internet access, analytics or new libraries without asking.
- Never delete an original before its copy was read back and matched. If anything fails, keep the original.
- Never edit or delete existing database tables. Raise the version in `Db.kt` and add a step in `onUpgrade`.
- Do not change the file format in `Seal.kt` without a way to open old files and backups.
- Test what changed: `./gradlew testDebugUnitTest`. Say plainly what was not tested.
