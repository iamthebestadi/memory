# Progress

"Checked by computer" means the code compiles against the Android and library definitions and, where noted, was really run.
**Nothing has been run on a phone yet.** Tick a box only after you tried it yourself.

| Phase | Written | Checked by computer | Checked on your phone |
|---|---|---|---|
| 0 Setup | Yes | Compiles | [ ] |
| 1 Gallery and guide | Yes | Compiles | [ ] |
| 2 Organize and Trash | Yes | 60-day rule tested | [ ] |
| 3 Share | Yes | Pairing and transfer format tested | [ ] two phones needed |
| 4 Encryption engine | Yes | Tested: sizes, damage, swapped files, keys, recovery code | [ ] |
| 5 Vault | Yes | Compiles | [ ] |
| 6 Backup and automatic encryption | Yes | Backup format tested | [ ] |
| 7 Smart features | Yes | Tested with made-up pictures | [ ] |
| 8 Editors | Yes | Eraser and auto improve tested | [ ] |

## Different from the first plan
- Screens use Android's built-in views instead of Jetpack Compose, and JobScheduler instead of WorkManager. Fewer libraries, smaller app, and the code could be checked before the first build.
- The eraser rebuilds the background from the same photo, without an AI model. Good for small things on sky, grass, sand or walls. Large objects leave marks.
- Events are guessed from time, place, speed and number of photos. Memory does not recognise faces or objects, so a wedding is a guess.
- Documents are found by looking for white pages with dark text. Expect mistakes.
- Trash items are encrypted from the start, not from Phase 5.
- After a lost connection, a transfer starts again. It does not continue from the middle.
- Android decides the date of an edited video copy, so it may appear under today.

## Test on your phone in this order, with copies of photos
1. Guide, Photos, viewer, albums.
2. Delete one photo, restore it from Trash, compare it.
3. Vault: hide one photo, close the app, open the vault, restore it.
4. Vault: wrong PIN 5 times, fingerprint, recovery code.
5. Vault backup, **Test a backup**, then restore it on a second phone.
6. Share between two phones. Then a video over 2 GB.
7. Editors: save a copy and check that the original is unchanged.
8. Automatic encryption with one test folder. Use real folders last.
