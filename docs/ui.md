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
- **Controls that need a node.** This build has none, so they keep their place, are drawn
  inert and carry a `NEEDS NODE` tag. Their status reads `NO NODE`, not `STOPPED`, because
  there is nothing to start. Nothing on screen shows a figure that was not measured.
- **The archive cards.** One card at the end of SYNC, EXPLORE and SETTINGS, in
  `ui/ArchiveCards.kt`. They are what this app has and PocketCore does not.

## Adding the node

The screens read `NodeUiState`, `ExplorerState`, `DescriptorState`, `ElectrumState` and
`EsploraState` from `node/LiteNode.kt`, and call `NodeActions`. A node has to publish those
states and implement that interface. The inert controls turn on by themselves once the
status is anything but `NOT_INCLUDED`.
