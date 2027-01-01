# PocketCore Archive

Bitcoin full node on your phone, at about half the storage.

- Every block is validated on the phone. Old ones leave it only after they arrived in the archive.
- **Lean archive** — the full history in a cloud folder, about 16 GB on the phone.
  Blocks 0–982,478 are 794 GB; the archive is estimated at about 334 GB without
  the pictures and text embedded in witness data, and about 376 GB with them.
  Every signature is kept. Estimates come from 975 real blocks, see
  [docs/lean-archive.md](docs/lean-archive.md).
- No bridge nodes. No trusted third parties. Verify, don't trust.

## Status

Early development. START runs Bitcoin Core 32.1 from the first block. Every block it has
validated is compressed and brought to a place you choose: a folder, a USB disk or Google
Drive. See [docs/node.md](docs/node.md) and
[docs/archive-location.md](docs/archive-location.md). Nobody has archived the whole chain
on a phone yet.

The figure of 464 GB that stood here before was an estimate, not a measurement.

## Team

- JBH — creator, product direction, design
- Iris — lead
- Kaya — vice-chair, quality
- Gilbert — chief engineer
- Stein — design, coding

## License

MIT. The app contains Bitcoin Core and libsecp256k1 (MIT) and the DB-IP country lite
database (CC BY 4.0); their notices are in `app/src/main/assets`.
