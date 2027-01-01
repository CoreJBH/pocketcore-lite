# PocketCore Archive

Bitcoin full node on your phone, at about half the storage.

- **Pruned mode** — validate everything, keep only what you need.
- **Lean archive** — the full history in a cloud folder, about 10 GB on the phone.
  Blocks 0–982,478 are 794 GB; the archive is estimated at about 334 GB without
  the pictures and text embedded in witness data, and about 376 GB with them.
  Every signature is kept. Estimates come from 975 real blocks, see
  [docs/lean-archive.md](docs/lean-archive.md).
- No bridge nodes. No trusted third parties. Verify, don't trust.

## Status

Early development. The storage engine works and is tested on real blocks. There is
no node around it yet: no P2P, no validation, no RPC. The place of the archive (a
folder, a USB disk or Google Drive) is chosen in the app, see
[docs/archive-location.md](docs/archive-location.md).

The figure of 464 GB that stood here before was an estimate, not a measurement.

## Team

- JBH — creator, product direction, design
- Iris — lead
- Kaya — vice-chair, quality
- Gilbert — chief engineer
- Stein — design, coding

## License

MIT
