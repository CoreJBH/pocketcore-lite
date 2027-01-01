# Choosing where the archive is kept

The screen **Archive location** decides where the archive of
[lean-archive.md](lean-archive.md) is written to and read from. The choice
survives a restart.

| Place | How it works | State |
|---|---|---|
| Folder on the phone, card, USB disk | Android's folder picker. No storage permission. | Works |
| Google Drive | Drive's own web interface | Works after a registration at Google, see below. Tested against an imitation of Drive, not yet against the real one. |
| Inside the app | The app's private folder | Works. Android deletes it together with the app. |

There is no node in the app yet, so there is no archive of the whole chain to put
there. What the app does today is **Test**: it sends the first 1,000 mainnet blocks
through the same code to the chosen place, rebuilds them from what comes back and
compares each one.

## What happens to the data

The archive's files are deleted in one place only after another copy was read back
and matched the hashes on the phone.

* **Changing the place** when files exist: every file is copied, read back and
  compared. The old place stays in use until the last one matches. Stopping,
  losing the connection or killing the app costs nothing, the copy continues. The
  old copy is deleted only when the owner presses the button for it. Copying runs
  while the screen is open.
* **Unplugged disk, lost permission, no connection:** the screen says which. New
  archive files wait on the phone. Old blocks cannot be read until the place is
  back. Recent blocks and coins do not need it.
* **Full:** the archive stops before the last 32 MB. What did not fit stays on the
  phone. A move that cannot fit does not start.
* **Another disk:** each archive has a folder named after a random number. A disk
  without the files is reported and not written to. Two phones can share one disk.
* **Permission lost for good,** or the disk appears under a new address: pick the
  folder again. When all files are there it is used at once.
* **The same folder reached in two ways** is recognised, so that clearing the "old
  copy" cannot delete the only one.
* A place that cannot continue a file or read from its middle is refused when it is
  chosen.

The list of what the files contain, with the hashes, is on the phone only. The
files alone are therefore not a backup.

## Google Drive

Drive does not offer itself in Android's folder picker, so it needs its own
connection. The app uses Google's sign-in for devices: it shows a code, the owner
enters it on Google's page, and the app gets access to **files it created itself**
(`drive.file`) and to nothing else. It never sees a password. There is no Google
library in the app, only HTTPS requests.

Google requires a registration for this. Once:

1. At [console.cloud.google.com](https://console.cloud.google.com) make a project
   and turn on the **Google Drive API**.
2. Set up the **OAuth consent screen** for external users and **publish** it. While
   it is in testing, every permission ends after 7 days.
3. Under **Clients**, make one of the type **TVs and Limited Input devices**.
4. In the app, open **Archive location**, **Google Drive**, **Connect**, and enter
   the client ID and secret.

The ID, the secret and the permission are encrypted with a key in the Android
Keystore. The permission can be withdrawn in the Google account at any time.

A free account has 15 GB. The whole archive needs about 334 GB (estimate).

## For the code around it

* Open the screen with `Intent(context, ArchivePlaceActivity::class.java)`, or use
  `ArchivePlaceScreen(onBack)` after `ArchivePlaces.attach(context)`. Until another
  screen links to it, a long press on the app's icon offers it.
* A node passes `ArchivePlaces.directory` and `ArchivePlaces.vault` to
  `PhoneStorage` and its archive to `ArchivePlaces.use`.
