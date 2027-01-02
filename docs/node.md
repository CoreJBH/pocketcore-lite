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
   ([lean-archive.md](lean-archive.md)), decodes the frame again and compares.
   What the phone keeps of these blocks for itself is made here too, see
   [What can be seen without the place](#what-can-be-seen-without-the-place).
5. Full packs go to the chosen place and are read back from there.
6. Core is asked to delete files whose blocks are all below three heights: what the place
   has confirmed, the two days or the week of step 2, and the coins Core has on its disk.

The last one matters because Core deletes files before it writes its coins. Killed in
between, it starts from the older coins and needs the blocks after them again.

## What can be interrupted

Everything, at any moment. The catalog of the archive is the only record of how far it is,
and it is written last. A tail without a catalog entry is dropped, and the blocks for it
are still in Core's files. `ChainArchiverTest` kills Core and the app at random places and
compares the archive with the chain byte for byte.

* **The place is out of reach or full.** Packs wait on the phone. At 640 MB, or at the
  limit, the node stops taking new blocks. Nothing is deleted. It goes on by itself.
* **Packs leave more slowly than blocks arrive.** With 4 GB of blocks as they came, the
  node stops taking new ones and has no peers for a while. That lasts only as long as
  something can still leave the phone. The NODE tab and the notification say so.
* **The limit is reached by what Core itself needs.** The same, and the screen says that
  a higher limit is needed.
* **Android ends the daemon.** It is started again, up to three times in a row.
* **"Delete node data".** Core starts again from the first block. The archive is kept and
  continues when Core is back where it was.

## What the phone needs

| | At today's height |
|---|---|
| Core's list of unspent coins | 11.5 to 13 GB, as measured on phones with PocketCore |
| The newest week of blocks | about 1.8 GB (estimate) |
| The archiver's own lists | about 1.4 GB (estimate) |
| The outlines of all older blocks | about 19 GB (estimate), 1.7 GB more every year |

The limit is 40 GB when nobody has chosen one. Below that not all outlines fit at the
end. The oldest ones are deleted first, and the node goes on. With 10 GB it stops near
the end, because Core alone needs more.

## What can be seen without the place

Of every archived block the phone keeps an outline (`BlockOutline.kt`): its
transactions, which coins each of them spent, and how much it paid to what kind of
script. Times come from the headers, which Core always has. So EXPLORE shows when how
much moved from which transaction to which, with the place out of reach.

Only the place has the addresses, scripts and signatures. EXPLORE fetches the addresses
of the transaction on the screen when the place answers, and says so when it does not.

The archive has no txids of old transactions, neither here nor in the place, because
each follows from those of its parents, back to the first block. A table of all of them
would take 48 GB. An old transaction is therefore named by its place: `57043:1` is
number 1 in block 57,043, counted from 0.

An outline follows from the structure of a frame, which is its first part. So an
archive that an older version made, or another phone, is not made again. The phone
fetches the structures, checks them against the hashes it has, and keeps the outlines.
That is about a tenth of the archive once, the newest first, in a thread of its own.

Measured with the archive that version 0.3.1 made of blocks 0 to 189,689 (811 MB):
142 MB were fetched in 1,179 requests, and the outlines take 47 MB. All 5,066,568
transactions in them have the amounts, parents and order of the real blocks. The 19 GB
for the whole chain are estimated from the 975 blocks in
[lean-archive.md](lean-archive.md), by adding up what these fields cost there.

## The registered descriptor's transactions

While a descriptor is saved in SETTINGS, its transactions stay on the phone whole, with
addresses and txids (`OwnTransactions.kt`). Core derives the scripts, for the first
1,000 addresses of each branch. Every block is looked through before it is archived, and
the newest ones once Core has caught up. What a replaced block held is taken back.

Blocks that were archived before the descriptor was saved are not looked through. A scan
finds the coins that are still unspent, and their transactions are fetched from the
place. Older ones whose coins are all spent are not found. Their txids, apart from
that of the transaction itself, are not known.

The list lies in the app's own folder like the chain, not encrypted. FORGET THE
DESCRIPTOR deletes it.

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
* The wallet servers of PocketCore.
