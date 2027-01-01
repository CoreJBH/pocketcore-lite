import re
p='app/src/main/java/com/corejbh/pocketcorelite/bitcoind/AssumeUtxo.kt'; s=open(p).read()
i=s.index('private val MAINNET = listOf('); j=s.index('\n    )\n',i)
s=s[:i]+"""private val MAINNET = listOf(
        AssumeUtxoCheckpoint(20_000, "00000000770ebe897270ca5f6d539d8afb4ea4f4e757761a34ca82e17207d886", "c85b88f201930d1a197f534fc3d2aebd2c159900489776d6d8cf18dd462a4e09", 20_500)"""+s[j:]
open(p,'w').write(s)
