# The screens

The app is called PocketCore Archive. The repository, the package
(`com.corejbh.pocketcorelite`) and the class names keep the earlier name, Lite, so an
installed copy still updates in place.

The four tabs, the launch screen and both themes are PocketCore's, taken from PocketCore
1.5.3 (`6b45635`). Layout, type sizes, spacing, icons, wording and motion are meant to be
the same; the colours are this app's own. To bring a later PocketCore change over, diff the
two `ui/` folders: the file names match.

## What is allowed to differ

- **Colour.** `core/LiteColors.kt` and the two palettes in `ui/Theme.kt`.
- **Name.** The title on NODE, the launch screen and the About card.
- **Controls without a function.** The snapshot and the two wallet servers of PocketCore
  are not in this app. Their cards keep their place, are drawn inert and carry a `NOT YET`
  tag. Nothing on screen shows a figure that was not measured.
- **The archive cards.** How far the chain is archived, on SYNC (`ui/ChainArchiveCard.kt`),
  and one card at the end of SYNC, EXPLORE and SETTINGS (`ui/ArchiveCards.kt`). They are what this app has and PocketCore does not.

## Where the values come from

The screens read `NodeUiState`, `ExplorerState` and `DescriptorState` from
`node/LiteNode.kt` and call `NodeActions`. `node/NodeBridge.kt` fills them from the
`bitcoind` package, so the `ui/` folder stays comparable with PocketCore's.
