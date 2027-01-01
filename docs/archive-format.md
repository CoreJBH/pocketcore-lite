# The re-encoded block archive: format and engine

> This is the first engine, which the demo screens still use. The one meant for a
> real archive is described in [lean-archive.md](lean-archive.md), with sizes
> measured on real blocks. The 464 GB below is an estimate.

This document describes the storage engine that PocketCore Archive carries in
`app/src/main/java/com/corejbh/pocketcorelite/core/`. It is the prototype of the
PocketCore Archive idea: a pruned node and a re-encoded archive are the same validator, and the
archive keeps every block at roughly half the room Core's own block files take.

Everything below is implemented and covered by unit tests that run on real
mainnet bytes. Figures taken from the team's era-measured re-encoding work
(zstd, object de-duplication) are marked as estimates; the prototype's own codec
is DEFLATE, and its measured numbers are the sample archive's.

## Two modes, one node

| | Pruned | Re-encoded archive |
|---|---|---|
| Keeps | compact chainstate + recent window | every block, re-encoded into 16-block frames |
| Validation | every block, then old blocks dropped | every block, all kept |
| Serves | `NODE_NETWORK_LIMITED` | `NODE_NETWORK` |
| Undo data | none kept | none kept |

`ModeTransitionManager` is the state machine between them:

* **Pruned to archive.** Only the blocks that were pruned are fetched; each frame
  is re-encoded and verified against its SHA-256 before it counts. The mode flips
  when the last frame is in, so a half-built archive is never advertised as one.
  The node serves throughout. A frame that fails is queued again, not counted.
* **Archive to pruned.** Whole frames below the prune window are deleted in one
  sweep. No revalidation happens, because nothing is being added.

## The 16-block frame

A frame is one compressed unit that stays addressable block by block. It is
`FrameFormat.BLOCKS_PER_FRAME` (16) blocks, chosen because the measured decode
cost of a 16-block zstd frame is a few milliseconds while its compression loss
against a solid stream is about 0.5%.

Per block, the frame keeps:

* the 80-byte header, verbatim, so a block is self-contained for random access;
* each transaction's version, lock time, inputs and outputs in re-encoded form:
  * an outpoint whose parent transaction is in an earlier block of the store
    becomes `(height, tx index, vout)` - 12 bytes instead of 36;
  * an outpoint whose parent is not in the store (a genesis coinbase, or a block
    before the archive's first height) stays a raw 32-byte txid plus vout, so the
    block still rebuilds to the same bytes. A parent in the same block stays raw
    too, because its txid could not be looked up while that block is being rebuilt;
  * every script, witness item and signature is an id into a per-frame
    dictionary, so a repeated pubkey or output script costs four bytes;
  * a canonical DER signature is stored as `(r, s, sighash)` - 65 bytes - and the
    DER framing is rebuilt on read. A non-canonical encoding (pre-BIP-66, padded
    lengths, negative integers) does not survive that rewrite, so it is stored
    raw and stays byte-identical.
* a witness flag and the witness stacks. A transaction that was serialized with
  the marker/flag pair keeps that form even if a stack is empty.

Nothing is dropped and nothing is re-derived from a different source: the engine
rebuilds the block's exact wire bytes. The tests compare the SHA-256 of the input
with the SHA-256 of the rebuilt block for every sample, and re-derive the merkle
root from the rebuilt transactions.

## The frame index

`frames.idx` is a 14-byte header followed by one fixed entry per frame:

```
header:  magic "PCLX" (4) | version (1) | blocks per frame (1) | frame count (4) | first height (4)
entry:   frame offset (8) | frame size (4) | block offset (4) x 16
```

One entry is `8 + 4 + 16 * 4 = 76` bytes; a frame index for 875,000 blocks
(54,688 frames) is 4.2 MB, which is why the design's 0.5 GB index budget is not
the constraint. An unused block slot is `-1`, which is how the final short frame
is described without a second count.

To read height `h`, the store computes `(h - firstHeight) / 16`, reads that
frame's compressed bytes, decompresses the payload and streams to the block's
uncompressed offset. Frames are therefore required to be full except the last
one; appending after a short frame is refused rather than silently misindexing.

`archive.dat` is an 8-byte header (magic `PCLA`, version, codec id, blocks per
frame) followed by the compressed frames.

`rev*.dat` is never written. Undo data is only useful while the next 288 blocks
are being validated; an archive that serves old blocks has no use for it.

## The sample archive, measured

The app ships four real blocks (mainnet 0, 170, 100000 and a real witness
transaction) and builds them into one short frame:

```
blocks=4  frames=1  raw=2115 B  payload=2131 B  frames=1882 B  index=90 B  stored=1972 B
raw/stored = 1.073x   raw/payload = 0.992x   index per frame = 90 B
```

The re-encoded payload is slightly larger than the raw blocks here because four
small blocks cannot amortize the dictionary and the per-block metadata. The
compression gain is a property of real eras and a real codec: the team measured
1.406x for zstd on Ordinals-era blocks, 2.317x with signatures split out, and
those measurements - not this sample - are what the 464.5 GB full-archive figure
for heights 0-870k rests on.

## The codec

Frames are written with a pluggable `FrameCompressor`; the archive header records
which one, so frames stay readable when the codec changes.

* `NONE` (0) - identity, for measuring the re-encoded payload.
* `ZSTD` (1) - reserved for the shipping codec (JNI). This prototype does not
  bundle it and refuses to read a zstd frame rather than guessing.
* `DEFLATE` (2) - the prototype codec, `java.util.zip.Deflater` level 9, raw
  stream. It exists so the whole path - encode, compress, index, seek, verify -
  runs on a phone and in a unit test without a native library.

## The compact chainstate

`ChainstateCompactor` models the chainstate Core keeps in LevelDB, at a fraction
of its size:

* a 26-bit bucket (the top 26 bits of the txid) and a 38-bit prefix - 64 bits in
  all, with the bucket implied by the row's position in the bucket directory;
* vout 5 bytes, creating height 3 bytes;
* the amount as a CompactSize varint (about 3.2 bytes for real amounts);
* the script as a 4-byte id into a de-duplicated script table.

The low 192 bits of the txid are not stored; they come back from the transaction
the outpoint reference names in the block archive. When two different txids share
a key and a vout, both move to an exception table with their full txid, so a
lookup always answers one coin. Fields that do not fit their slot (a vout above
2^40, a height above 2^24) take the same exception path instead of being cut.

Row width is 17 bytes before the amount (5 prefix + 5 vout + 3 height + 4 script
id). The design's 15.23 B/UTXO figure counts the same row without the prefix
(5 vout + 3 height + 3.2 amount + 4 script); with the prefix the model is about
20 B. The bucket directory is one 4-byte offset per bucket plus a sentinel:
`(2^26 + 1) * 4 = 268,435,460` bytes. With 175 M UTXOs and 60 M unique scripts
at an average 22 bytes, the projection is about 5.2 GB - the design's 3.9-4.1 GB
assumes a tighter script table and no 5-byte prefix.

## What this prototype does not do

* No connection to the node. The app's node uses the archive of lean-archive.md; this engine is only run by its tests, on the sample.
* The store appends and prunes; it cannot prepend a frame below an existing
  first frame. A live pruned-to-archive backfill needs that prepend (or a
  backfill that writes down from the prune boundary); the state machine and the
  frame format already allow it.
* The transaction reference map is rebuilt by scanning frames when a store is
  reopened. A shipping store persists the transaction offset index the design
  budgets at 6-8 GB.
* No signing key. `assembleRelease` writes an unsigned APK, and the key's owner
  signs it outside this repository.

## Verifying

```
./gradlew test assembleDebug
```

The unit tests parse and round-trip real mainnet blocks, compare SHA-256 before
and after encoding, walk the frame index layout (76-byte entries), prune and
reopen an archive, exercise the chainstate round trip and its exception table,
and drive the transition state machine through failure, retry, pause and sweep.
