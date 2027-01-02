# Choosing where the archive is kept

The screen **Archive location** decides where the archive of
[lean-archive.md](lean-archive.md) is written to and read from. The choice
survives a restart.

| Place | How it works | State |
|---|---|---|
| Folder on the phone, card, USB disk | Android's folder picker. No storage permission. | Works |
| Google Drive | An account of the phone, and Drive's web interface | Needs the registration below. Tested against an imitation of Drive, not yet against the real one. |
| Inside the app | The app's private folder | Works. Android deletes it together with the app. |

The node brings the archive there while it validates the chain, see
[node.md](node.md). **Test** tries the place without it: it sends the first 960 mainnet blocks
through the same code to the chosen place, rebuilds them from what comes back and
compares each one.

## What happens to the data

The archive's files are deleted in one place only after another copy was there in full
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

The phone keeps the list of what the files contain, with the hashes. A copy of it is
put beside them every few files. Another phone goes on from the saved state of the
node, see [node.md](node.md).

* **The files are gone,** or some end too early: nothing is added until the owner has
  chosen between START OVER and GO ON WITHOUT. A folder that comes back out of the trash
  is noticed within a minute.
* **The permission for Google Drive ends** or is withdrawn: the screen says
  CONNECT AGAIN. Nothing is lost, and uploads continue where they were.

## How much stays on the phone

| | Usually | At most |
|---|---|---|
| A week, in Bitcoin's own format | 8.6 GB | 10 GB, by archiving a few blocks early |
| A month: the newest two days as they came, the rest as copies of archive files | 11.7 GB | 13.3 GB |

These are estimates for today's chain, from the measurements in
[lean-archive.md](lean-archive.md). A copied block takes 1.1 MB instead of 0.6 MB,
because it also keeps the txids, coins and addresses that the archive has in older
files (measured on 109 recent blocks: 0.63 and 0.47 MB). Without them it could not be
read without a connection.

The limit is 10 GB unless a larger one is chosen. `PhoneStorage.makeRoom` keeps it,
with room for rewriting a part of the coin table. Near the limit, in this order:

1. Full archive files go to the chosen place.
2. Copies of files that are safely there are deleted, the oldest first.
3. Recent blocks are archived early. The newest 288 always stay.
4. If that is not enough, for instance after a long time without a connection,
   `connect` refuses new blocks and `PhoneState` says why. Nothing that exists only
   on the phone is ever deleted.

Lower limits than 10 GB are not offered: the coins and what belongs to them already
need up to 8.8 GB.

## Google Drive

Drive does not offer itself in Android's folder picker. The app therefore asks
Google Play services for permission: the owner picks one of the phone's accounts and
agrees on Google's page. The app gets access to **files it created itself**
(`drive.file`) and to nothing else. It sees no password, and there is no secret or
client ID in it.

Google recognises an app by its package name and the fingerprint of its signature.
Whoever signs the app registers both, once:

1. At [console.cloud.google.com](https://console.cloud.google.com) make a project
   and turn on the **Google Drive API**.
2. Under **Google Auth Platform**, give the app's name and choose **External**.
3. Under **Audience**, **Publish app**. While the app is being tested, only accounts
   listed there can connect, and each has to connect again after 7 days.
4. Under **Clients**, make one of the type **Android** for each signature the app is
   given: package `com.corejbh.pocketcorelite` and the SHA-1 of the signing key. A
   copy signed with another key cannot connect.

`drive.file` is not a sensitive permission, so Google asks for no review of the app.
Only showing its name and logo on the consent page needs one.

This part uses Google's `play-services-auth` library, which is not free software,
and a phone with Google Play services. Everything else works without it.

A free account has 15 GB. The whole archive needs about 345 GB there, and about 38 GB
more each year (estimates).

The owner chooses how much stays free in the account: 5, 20 or 50 GB. At that point the
node stops taking blocks and says so. Nothing is deleted to make room.

## What stays on the phone

Every frame is cut in two (see [lean-archive.md](lean-archive.md)). The flow, about 30 GB
for the whole chain, stays on the phone in `archive/flow`, one file for each pack. The
packs in the place cannot be read without it, and it says nothing about addresses without
the packs. Its hashes are in the catalog, so a part that went bad is noticed when it is
read, and a pack is not sent while its flow is not right.

Uninstalling the app or clearing its data deletes the flow. So as long as the place has
110 GB more than is needed to keep free, a copy of each flow file is put beside its pack,
as `flow-NNNNNN.pack`. The phone reads such a copy when its own is missing or damaged, and
a phone that took the archive over fetches all of them. After that point there are no more
copies, because the packs need the room. A way to copy the rest to another folder is not
built yet.

## For the code around it

* There is one `CloudArchive` for the app's folder, and `ArchivePlaces` owns it. The node
  gets it from `ArchivePlaces.openForNode()` and appends to it.
* `ArchivePlaces.plan()` says how much stays on the phone.
