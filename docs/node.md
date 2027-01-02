# The node and the growing archive

START runs Bitcoin Core 32.1 on the phone, from the first block. Blocks that Core has
validated are compressed and brought to the chosen place, and then deleted here.

## Bitcoin Core

`app/src/main/jniLibs/arm64-v8a/libbitcoind.so` is the file PocketCore ships: Core 32.1,
unmodified, built by PocketCore's `scripts/build-bitcoind-android.sh`. Its SHA-256 is
pinned in `app/build.gradle.kts` and compared before every start. The package `bitcoind`
is PocketCore's `core` package at `6b45635`, without its wallet servers and snapshots.

On mainnet Core runs with `prune=1`. With this value it deletes a block only when the app
asks for it. Signet and Testnet4 are not archived; they keep their newest blocks on the phone.

## How a block leaves the phone

1. Core validates and connects it.
2. It is at least a week deep (1,008 blocks). While Core is catching up or room is short,
   two days (288) are enough. Core needs these newest blocks for a reorganization.
3. `CoreBlockFiles` reads it from Core's `blk*.dat`, and what it spent from `rev*.dat`.
   Core writes that second file only for blocks that it has validated. The block's hash,
   its merkle root and the checksum of the undo data are compared.
4. `ChainArchiver` encodes up to 64 blocks into a frame
   ([lean-archive.md](lean-archive.md)), decodes the frame again and compares. Of the
   keys that the archive leaves out, some are found again at this point, see below.
5. A pack goes to the chosen place only when it is full, so nothing is added to it any
   more. Every frame that the catalog lists for it has to be in the file. Then the place
   has to hold that same file: Google Drive tells the SHA-256 of what it stores, and a
   piece is read to see that reading works. From every other place the whole file is
   read back and compared with the catalog.
6. Core is asked to delete files whose blocks are all below three heights: what the place
   has confirmed, the two days or the week of step 2, and the coins Core has on its disk.

The last one matters because Core deletes files before it writes its coins. Killed in
between, it starts from the older coins and needs the blocks after them again.

### What is checked once and not twice

Finding a left-out key from its signature took three quarters of the archiver's work. A
key is left out only of the plain forms of a spend, and only when its hash is the one in
the coin. Such a spend is valid only when the signature fits that key, so a block of the
chain already says that the key can be found. What could go wrong is how this app
computes the signed message, and that depends on the kind of signature. So keys are found
again for every rare kind, for the first input of every very large transaction, and for
one in sixty-four of the rest. Every other byte of every block is compared.

Core keeps all its own checks and its own default for `assumevalid`.

### What went wrong in 0.3.0 and 0.3.1

While a full pack was on its way, the next one was begun. The sender then took that one as
well, although it was still being filled. What was added to it during its upload was
neither sent nor kept, the catalog had it all the same, and Core deleted the blocks. The
pack was compared after the upload, but with what had been sent and not with the catalog.
The tests that compared 189,696 rebuilt blocks wrote to a folder on the same disk. An
upload took no time there, so nothing was ever added during one. `ChainArchiverTest` now
adds blocks in the middle of uploads.

The app looks for such files when it starts. When blocks are missing, or the whole
folder is, it stops adding and says so, and the owner chooses: START OVER begins at the
first block with a new folder and does not touch the old one, GO ON WITHOUT leaves them
missing.

## Heat

The warmer the battery, the less the app does. Up to 25 °C it works at full speed, at
40 °C and above at 10%, and in between on a straight line: 70% at 30 °C, 40% at 35 °C,
22% at 38 °C. A reading is taken every five seconds and followed gradually, so that the
speed does not jump. The NODE tab and the notification show the temperature and the share.

* **Bitcoin Core** has no setting for this. `CorePace` halts it for the rest of every
  quarter of a second with SIGSTOP and lets it go on with SIGCONT. Its peers stay connected.
* **The archiver** rests after each frame in proportion to the time it took. Below half
  of the speed it does one thing at a time.
* **Nothing stops because of the battery's temperature.** When Android itself says
  CRITICAL, the archiver rests and Core gets 5%, until Android takes that back. At SEVERE
  both work at 10%. Without a battery temperature Android's status alone decides.

Up to 0.3.1 the app switched Core's network off instead, 25 of every 40 seconds from 40 °C
on, and entirely from 43 °C until the phone was down to 38 °C. That dropped every peer each
time, while the archiver went on at full speed and kept the phone warm.

The sync profile in SETTINGS sets how much is done at once at full speed. How warm a real
phone gets was not measured yet.

## What can be interrupted

Everything, at any moment. The catalog of the archive is the only record of how far it is,
and it is written last. A tail without a catalog entry is dropped, and the blocks for it
are still in Core's files. `ChainArchiverTest` kills Core and the app at random places and
compares the archive with the chain byte for byte.

* **The place is out of reach or full.** Packs wait on the phone. At 640 MB, or at the
  limit, the node stops taking new blocks. Nothing is deleted. It goes on by itself.
* **Blocks arrive faster than they are archived or sent.** Archiving a block is more work
  than validating it, so this is the ordinary case. Bitcoin Core then gets less of every
  second, in the same way as when the phone is warm, until both go on at the same speed.
  Up to 0.3.1 Core ran ahead until its network was switched off, so that again and again
  there were no peers for a while. That is still what happens when 4 GB of blocks as they
  came, or 640 MB of packs, are on the phone after all. The NODE tab and the notification
  say so, and it goes on by itself.
* **The limit is reached by what Core itself needs.** The same, and the screen says that
  a higher limit is needed.
* **Android ends the daemon.** It is started again, up to three times in a row.
* **"Delete node data".** Core starts again from the first block. The archive is kept and
  continues when Core is back where it was.

## What the phone needs

| | At today's height |
|---|---|
| Core's list of unspent coins | 11.5 to 13 GB, as measured on phones with PocketCore |
| The part of the archive that stays on the phone | about 30 GB (estimate), 2.6 GB more each year |
| The newest week of blocks | about 1.8 GB (estimate) |
| The archiver's own lists | about 1.4 GB (estimate) |

Together about 45 GB, and 48 GB while Core tidies its coins. The smallest limit is 55 GB.

## Measured

Core 32.1 on a computer, fed with the real blocks 0 to 189,999 from a file, packs going to
a folder: 2,190 MB of blocks became an archive of 811 MB. No figure from a phone yet.

## Going on from another phone

A second phone can take over what the first one piled up instead of starting at the
first block. It never has to believe the first phone, the place or this app's files
there.

Bitcoin Core's source contains, for a few heights, the hash of all coins at that
height. They are there for its own snapshots and were checked by many people. This
app uses the same list (`AssumeUtxo.kt`).

1. The first phone stops once, at the newest of these heights. Core always goes a few
   blocks further than it is told, so it is started without a network and takes those
   back. Then its files, the archiver's lists and the blocks that are still on the
   phone are saved beside the archive. That is about 16 GB and the node does not run
   meanwhile. It goes on by itself afterwards (`StateSaver.kt`).
2. The second phone opens the same place, for Google Drive with the same account, and
   looks for archives in ARCHIVE LOCATION. CHECK AND USE fetches the state into a
   folder nothing else uses.
3. Core opens it there without a network, reads every coin and hashes them. Only when
   the height, the hash of the block and the hash of the coins are those in Core's
   source does the state replace the phone's own node (`StateCheck.kt`,
   `StateTaker.kt`). Anything else is deleted, and the screen says what was wrong.
   There is no button that skips this.
4. The second phone validates every block after that height itself.

Only one phone may add to an archive, because two would write different files under
the same names. Who it is stands in the place as the name of a small file
(`Writer.kt`), and every phone looks there before each file it sends. The owner
chooses who it is while taking over. The other phone can only go on without adding.

## Not there yet

* Taking over works from a height Core knows. Before the first phone is there, there is nothing to take over.
* EXPLORE asks Core. It shows only the header of a block that has left the phone.
* The wallet servers of PocketCore.
