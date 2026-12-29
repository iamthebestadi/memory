# How Memory protects your photos, in plain words

**Get a security developer to review `Seal.kt`, `Keys.kt` and the `Sealed` part of `Library.kt` before trusting this with photos you cannot lose.**

## What is protected
- Vault items, Trash and encrypted gallery items are stored with AES-256-GCM (Google Tink), in 1 MB chunks, with a new key for each file. Names, dates and places of these items are encrypted too.
- There are three separate key sets: Trash, gallery and vault. Opening one does not open another.
- The vault and gallery keys open with your PIN **together with** a key inside the phone's secure hardware, with your fingerprint, or with the recovery code.
- After 5 wrong PINs the waiting time grows from 30 seconds to 1 hour. Changing the clock or restarting does not help. Nothing is ever wiped.
- An original is deleted only after its encrypted copy was written, read back and matched.
- Phone to phone: a new key for each transfer, given only to the phone whose QR code was scanned. Changed or incomplete files are refused.
- The app has no internet permission. The build fails if one appears.

## What is not protected
- **Normal photos.** Until you hide or encrypt them they are ordinary files that other apps can see.
- **Uninstalling Memory or clearing its data deletes the vault.** Only a backup can bring it back.
- **Losing both the PIN and the recovery code** means nobody can open the vault, including you.
- Someone who knows your PIN and holds your phone can open it. A 6-digit PIN protects through the phone's hardware, not by its length.
- A rooted or infected phone can read photos while they are open.
- "Deleted" files may leave traces in the phone's memory. Copies made earlier by cloud apps or WhatsApp are not removed.
- The Trash opens without a PIN for anyone using your unlocked phone.
- Anyone who installs Memory sees the guide, so the existence of a vault feature is not secret. Yours has no visible button.
- While an encrypted video is being edited, an unlocked copy sits in Memory's private storage. It is removed afterwards, or at the next start after a crash.
- Shared copies are outside Memory's control.
