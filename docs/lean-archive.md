# The lean archive: full history in a cloud folder, about 10 GB on the phone

This describes the storage engine in
`app/src/main/java/com/corejbh/pocketcorelite/archive/`. It replaces the plan in
[archive-format.md](archive-format.md) as the way the app keeps old blocks; the
older engine is still what the app's demo screens run on.

Every number below says how it was obtained. **Measured** means the code in this
repository did it on real mainnet bytes. **Estimated** means a measurement on a
sample was scaled up.

## Result

Mainnet blocks 0 to 982,478 are 794.25 GB in Bitcoin's own format. That figure is
measured: it is the sum of all block sizes. It is what Core calls `blk*.dat`,
without the roughly 100 GB of undo files.

| What is kept | Whole chain | How |
|---|---|---|
| Everything except files and text embedded in witness scripts | **334 GB** (± 7) | estimated from 975 blocks |
| Everything, byte for byte | **376 GB** (± 8) | estimated from 975 blocks |
| Everything, byte for byte, blocks 0 to 139,711 only | 465.5 MB to 180.6 MB (38.8 %) | measured |

No signature is dropped in any row. The sample is 64 stretches of up to 16
consecutive blocks, one from each 1/64 of the chain's bytes, 1.31 GB together.
The range is one standard error of the mean over the 64 stretches. The chain
grows by about 85 GB a year in the original format and by about 31 GB a year in
this one (estimated from the seven newest stretches).

Where the bytes go, first row, estimated from the same blocks:

| Part | GB | Can it shrink further? |
|---|---|---|
| Signatures, 64 bytes each | 248.7 | No. They are random numbers. |
| 20-byte key and script hashes, each stored once | 34.4 | No, for the same reason. |
| 32-byte keys and hashes, each stored once | 20.0 | No. |
| Parents, amounts, repeats, scripts, everything else | 30.3 | A little. |
| Block headers and loose bytes | 1.0 | |

### How this was checked

* **From the archive alone.** Blocks 0 to 139,999 went through `PhoneStorage`,
  were uploaded to a folder standing in for the cloud, and `ArchiveReplay` rebuilt
  the 139,712 that were archived, reading nothing but the archive. All of them had
  the original SHA-256.
* **Newer blocks.** For the 975 sample blocks the rebuilt bytes were compared with
  the original, with every left-out key recovered from its signature. The parents
  of these blocks lie outside the sample, so their txids, amounts and scripts, and
  the question whether an address or key had appeared before, came from passes over
  the whole chain. All 975 came back equal, with 4,403,271 keys recovered. 543 of them hold no embedded data and came back as
  the original byte for byte; the other 432 were compared without it. For the
  second row those 432 were only sized, not rebuilt.
* **In this repository.** The unit tests cover both on a synthetic chain with every
  spend type, two real mainnet blocks, interrupted uploads, a store that returns
  changed data, a killed app, a reorganization, starting offline and scripts of
  kinds that do not exist yet.

The blocks come from the AWS public blockchain data set and were rebuilt from its
tables; each was accepted only if its txids, merkle root, header hash and size were
right. About 5 % of the sampled heights were left out because the tables omit the
sequence number of coinbase inputs.

## What a frame leaves out

A frame is about 6 MB of consecutive blocks, some 2.5 MB when stored.

* **Previous txids.** 32 bytes become the parent's place in the chain: height,
  index, output. About 22 bits.
* **Public keys of key-hash spends.** The signature and the signed message leave two
  candidates, and the hash in the spent coin picks one. An estimated 2.8 billion keys
  of 33 bytes, the largest single saving.
* **Repeated hashes and keys.** Each 20-byte or 32-byte item is numbered when it is
  first stored. Later uses are the number.
* **Framing.** DER, push opcodes, the witness program inside a nested script, the
  second half of uncompressed keys.
* The rest goes through an adaptive arithmetic coder with separate statistics for
  each field. There is no native code and no new dependency.

What does not have the expected shape is stored literally. A transaction type that
is invented tomorrow costs more bytes and nothing else.

### Embedded files and text

`EmbeddedData` removes the contents of `OP_FALSE OP_IF ... OP_ENDIF` branches from
taproot script spends. That is where inscriptions put pictures and text, whatever
protocol wrote them. The branch never runs, so amounts, addresses and the validity
of the spend do not depend on it. Its length is recorded.

What this gives up, for the affected transactions only: the block no longer has its
original bytes, so it cannot be served to other nodes; its witness commitment
cannot be checked again; and the signature of that one input cannot be checked
again. Txids do not cover witness data, so every txid and the merkle root still
match the header.

`OP_RETURN` outputs stay. A txid does cover them, so removing one means storing its
transaction's 32-byte txid instead, and all of them together take about 1.2 GB
once encoded. Long ones are too rare to matter.

`PhonePlan.dropEmbeddedData` switches this off.

## On the phone

| Part | Size | How |
|---|---|---|
| Unspent coins | 5.8 GB, up to a sixth more between merges | estimated from every coin in 1/64 of the key range (2,524,003 coins, 36.1 bytes each) |
| The last 1,008 blocks as they came, with undo data | 1.8 GB | blocks measured (1.63 GB), undo estimated |
| Memory of known addresses and keys | 0.8 GB | fixed size |
| Block headers | 79 MB | 80 bytes each |
| Catalog of frames, with their hashes and the places of their parts | 11 MB | 96 bytes each |
| Packs waiting for upload | 0.06 to 0.13 GB | fixed size |
| **Together** | **about 8.6 GB** | |

`PhoneStorage.use()` reports the real numbers.

New blocks arrive in Bitcoin's format and stay in it for 1,008 blocks, so a
reorganization never touches the archive. After that they are encoded, decoded
again and compared, and only then deleted. Frames refer backwards only and packs
are never rewritten, so nothing that was uploaded changes.

The memory of known items is a cache. When it has forgotten an item, the item is
stored a second time. It has room for about 60 million items, roughly seven weeks
at today's rate (estimated). Holding the last two months misses about 1.1 GB of the 24 GB
that repeats of output addresses save (measured on the sample).

What can be seen of old blocks without the cloud lies on the phone as well, about 19 GB
for the whole chain. See [node.md](node.md#what-can-be-seen-without-the-place).

## In the cloud

Packs of 64 MB, written once. `ObjectStore` is the whole interface: how much of an
upload has arrived, continue it, read a range. A pack is deleted from the phone
after it was read back unchanged.

The store is not trusted. The phone keeps a hash for every frame, made when it
encoded blocks it had validated itself. Data is checked in 32 KB pieces, so looking
at one transaction fetches its frame's structure, about 0.2 MB for recent blocks,
and a few pieces, instead of the whole frame. The amounts and addresses it was
funded from take about as much again for each parent.

To a cloud drive every request is a trip, about 0.9 s from a phone to Google Drive
(measured once: 13 requests in 13.1 s, 30 in 27.2 s), whatever its size. So a read
first works out what it needs and then asks for it together:

1. The structure of the frame, and the hashes of its pieces.
2. The rest of what was asked for, and the addresses that older frames hold. Their
   places come from `frames.layout`, 12 bytes for each frame on the phone. Without
   that file they are learned from the frames and written down again.

Pieces less than 128 KB apart come in one request, and up to eight requests are on
their way to Drive at once. When Drive answers that it is too much, the number is
halved, the request waits and is sent again; the number grows back with success.

Requests counted on 16 real frames from blocks 287,328 to 784,211, where the piece
an older frame is asked for is estimated:

| | Requests, median | One after another, before |
|---|---|---|
| One transaction | 5, in two rounds | 7 |
| Ten transactions of a block | 20, in two rounds | |
| A whole block | 2,661, at most 13,555 | 5,094, at most 16,948 (38 frames) |

A whole old block stays slow, because most of its addresses are stored once, in
the frames where they first appeared. A screen should ask for the transactions it
shows, with `CloudArchive.transactions`. The blocks of the last week have their
addresses beside them on the phone and need no request.

The provider sees which pieces are read and when, and could guess from that which
old transaction interests you. The contents are public anyway.

## Limits

* **The coins are Bitcoin Core's.** The app archives what Core has validated, see
  [node.md](node.md), and Core keeps its own list of coins. `PhoneStorage` and
  `CoinTable` are the smaller storage of this document; the app does not use them.
* **The place is chosen in the app.** See [archive-location.md](archive-location.md).
  Google Drive needs a registration at Google by the app's owner.
* **Lookups are by height and position.** Finding a transaction by txid or address
  needs an index that is not built.
* **Exact bytes of one old block cannot be read on their own.** A stored input names
  its parent's place. Its txid follows from the parent's contents, and those from
  its parents'. `ArchiveReplay` therefore works from the first block on. A table of
  all txids would remove the limit and cost 48 GB. The engine in archive-format.md
  has the same property without saying so: reading one block there walks back
  through its ancestors.
* **Recovering a key takes about 0.5 ms** on one server core, so checking a recent
  block after encoding it takes about three seconds. A phone has not been timed. That is fine for new blocks.
  For the whole history it is hundreds of core hours, so the first archive is a job
  for a computer.
