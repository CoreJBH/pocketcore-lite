package com.corejbh.pocketcorelite.bitcoind

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Explorer parsers against responses captured from a real Bitcoin Core 32.1
 * regtest node (see tools/test-rpc.py).
 */
class ExplorerModelsTest {

    private val block = JSONObject(
        """
        {"hash":"79b0ddf7370fa71897a2cb287d053c9c8a8f22b429a362960a24137a30437e49",
         "confirmations":1,"height":101,"version":536870912,"versionHex":"20000000",
         "merkleroot":"403c8dcd3b3806540dbe69c541b5b3c1695f5d2e4af3f39885331a47fdcb1826",
         "time":1795171918,"mediantime":1795171917,"nonce":0,"bits":"207fffff",
         "target":"7fffff0000","difficulty":4.656542373906925e-10,
         "chainwork":"cc","nTx":2,"previousblockhash":"39c366f241545c7d20cebea34131a62b36f5973c8353f52858d75c0f5293b456",
         "size":428,"strippedsize":248,"weight":1172,
         "tx":[{"txid":"a1","version":1,"size":100,"vsize":100,"weight":400,"locktime":0,
                "vin":[{"txid":"prev","vout":0,"scriptSig":{"hex":""},"is_coinbase":true}],
                "vout":[{"value":50.0,"n":0,"scriptPubKey":{"type":"witness_v0_keyhash","hex":"0014aa","address":"bcrt1qexample"}}]},
               {"txid":"a2","version":1,"size":200,"vsize":110,"weight":440,"locktime":0,
                "vin":[],"vout":[{"value":49.5,"n":0,"scriptPubKey":{"type":"witness_v0_keyhash","hex":"0014bb","address":"bcrt1qother"}}]}]}
        """.trimIndent()
    )

    private val header = JSONObject(
        """
        {"hash":"79b0ddf7370fa71897a2cb287d053c9c8a8f22b429a362960a24137a30437e49",
         "confirmations":1,"height":101,"version":536870912,
         "merkleroot":"403c8dcd3b3806540dbe69c541b5b3c1695f5d2e4af3f39885331a47fdcb1826",
         "time":1795171918,"nonce":0,"bits":"207fffff","difficulty":4.65e-10,"nTx":2,
         "previousblockhash":"39c366f2"}
        """.trimIndent()
    )

    private val transaction = JSONObject(
        """
        {"txid":"cb06c558701dcedc7ddab42c5789fdd32865ef6557ced8d16fd101748a8f160e",
         "version":2,"size":141,"vsize":59,"weight":234,"locktime":0,
         "blockhash":"79b0ddf7","blocktime":1795171918,"confirmations":1,
         "vin":[{"txid":"b968d82b","vout":0,"scriptSig":{"hex":""},"txinwitness":["00"]}],
         "vout":[{"value":49.4999718,"n":0,"scriptPubKey":{"type":"witness_v0_keyhash","hex":"0014cc","address":"bcrt1qdest"}},
                 {"value":0.0000282,"n":1,"scriptPubKey":{"type":"witness_v0_keyhash","hex":"0014dd","address":"bcrt1qchange"}}]}
        """.trimIndent()
    )

    @Test
    fun parsesBlockWithTransactions() {
        val parsed = BlockInfo.fromBlock(block)
        assertEquals(101L, parsed.height)
        assertEquals(2, parsed.txCount)
        assertEquals(2, parsed.transactions.size)
        assertEquals(428L, parsed.size)
        assertEquals(1172L, parsed.weight)
        assertFalse(parsed.headerOnly)
        assertEquals("bcrt1qexample", parsed.transactions[0].outputs[0].address)
        assertEquals("witness_v0_keyhash", parsed.transactions[0].outputs[0].type)
        assertTrue(parsed.transactions[0].isCoinbase)
        assertTrue(parsed.transactions[1].isCoinbase.not())
        // getblock does not repeat blockhash/confirmations inside each entry, so
        // a transaction of a confirmed block must not be labelled MEMPOOL.
        assertFalse(parsed.transactions[0].inMempool)
        assertFalse(parsed.transactions[1].inMempool)
    }

    @Test
    fun aBlockTransactionIsNeverInTheMempool() {
        // The same entry that reads as a mempool transaction on its own (no
        // blockhash, no confirmations) is part of a block once getblock returns
        // it, and only the block decides where it is.
        val loose = TxSummary.from(JSONObject("""{"txid":"a2","vin":[],"vout":[]}"""))
        assertTrue(loose.inMempool)
        val inBlock = BlockInfo.fromBlock(block).transactions.first { it.txid == "a2" }
        assertFalse(inBlock.inMempool)
    }

    @Test
    fun parsesPrunedHeaderOnly() {
        val parsed = BlockInfo.fromHeader(header)
        assertTrue(parsed.headerOnly)
        assertEquals(101L, parsed.height)
        assertEquals(2, parsed.txCount)
        assertNull(parsed.size)
        assertNull(parsed.weight)
        assertTrue(parsed.transactions.isEmpty())
        assertEquals("39c366f2", parsed.previousHash)
    }

    @Test
    fun parsesConfirmedTransaction() {
        val parsed = TxSummary.from(transaction)
        assertEquals(1, parsed.inputCount)
        assertEquals(2, parsed.outputCount)
        assertEquals(1, parsed.outputs[1].index)
        assertEquals(59L, parsed.vsize)
        assertEquals(234L, parsed.weight)
        assertEquals(49.4999718 + 0.0000282, parsed.totalOut, 0.00000001)
        assertEquals(4_950_000_000L, parsed.totalOutSats)
        assertFalse(parsed.inMempool)
        assertNull(parsed.fee)
        assertNull(parsed.feeSats)
        assertEquals(1795171918L, parsed.blockTime)
    }

    @Test
    fun parsesMempoolTransaction() {
        val json = JSONObject(transaction.toString())
        json.remove("blockhash")
        json.remove("confirmations")
        val parsed = TxSummary.from(json)
        assertTrue(parsed.inMempool)
    }

    @Test
    fun computesFeeWhenPrevoutsAreKnown() {
        val json = JSONObject(transaction.toString())
        json.getJSONArray("vin").getJSONObject(0).put(
            "prevout",
            JSONObject("""{"value":49.5,"scriptPubKey":{"address":"bcrt1qsrc"}}""")
        )
        val parsed = TxSummary.from(json)
        assertEquals(49.5 - 49.4999718 - 0.0000282, parsed.fee!!, 0.00000001)
        assertEquals("bcrt1qsrc", parsed.inputs[0].address)
        assertEquals("bcrt1qdest", parsed.outputs[0].address)
        // The same fee in integer satoshis: this transaction's prevout covers its
        // outputs exactly, so there is nothing left over and nothing to drift.
        assertEquals(4_950_000_000L, parsed.inputs[0].valueSats)
        assertEquals(2_820L, parsed.outputs[1].valueSats)
        assertEquals(0L, parsed.feeSats)
    }

    @Test
    fun aFeeIsExactSatoshiArithmetic() {
        // 0.1 + 0.2 is 0.30000000000000004 in Double, so summing output amounts
        // that way gives a transaction whose inputs cover it a fee of about
        // -5e-17 BTC instead of zero.
        val json = JSONObject(
            """
            {"txid":"f1","version":2,"size":100,"vsize":100,"weight":400,"locktime":0,
             "vin":[{"txid":"a","vout":0,"prevout":{"value":0.3,"scriptPubKey":{"address":"bc1qa"}}}],
             "vout":[{"value":0.1,"n":0,"scriptPubKey":{"address":"bc1qb"}},
                     {"value":0.2,"n":1,"scriptPubKey":{"address":"bc1qc"}}]}
            """.trimIndent()
        )
        val parsed = TxSummary.from(json)
        assertEquals(30_000_000L, parsed.totalOutSats)
        assertEquals(0L, parsed.feeSats)
        assertEquals(0.0, parsed.fee!!, 0.0)
        assertEquals(30_000_000L, parsed.inputs[0].valueSats)
    }

    @Test
    fun manyTinyOutputsAddUpWithoutDrift() {
        // A thousand outputs of one satoshi each: a Double sum of 0.00000001
        // repeated is exactly where the accumulated error used to show.
        val outputs = (0 until 1_000).joinToString(",") { "{\"value\":0.00000001,\"n\":$it}" }
        val json = JSONObject(
            """{"txid":"f2","version":2,"size":100,"vsize":100,"weight":400,"locktime":0,
                "vin":[{"txid":"a","vout":0,"prevout":{"value":0.001}}],
                "vout":[$outputs]}""".trimIndent()
        )
        val parsed = TxSummary.from(json)
        assertEquals(1_000L, parsed.totalOutSats)
        assertEquals(100_000L - 1_000L, parsed.feeSats)
    }

    @Test
    fun aPrevoutWithAFractionOfASatoshiStillGivesAWholeFee() {
        val json = JSONObject(transaction.toString())
        json.getJSONArray("vin").getJSONObject(0).put(
            "prevout",
            JSONObject("""{"value":49.500000019,"scriptPubKey":{"address":"bcrt1qsrc"}}""")
        )
        val parsed = TxSummary.from(json)
        assertEquals(4_950_000_002L, parsed.inputs[0].valueSats)
        assertEquals(2L, parsed.feeSats)
    }

    @Test
    fun parsesScanResultWithScriptPubKeys() {
        val scan = JSONObject(
            """
            {"success":true,"txouts":103,"height":102,"bestblock":"3999",
             "total_amount":5050.5000282,
             "unspents":[
               {"txid":"b3f5","vout":0,"scriptPubKey":"0014751e76e8199196d454941c45d1b3a323f1433bd6",
                "desc":"wpkh([6750c14c/84h/1h/0h/0/0]029aaa)#8s9fl780","amount":50.0,"height":60},
               {"txid":"c7d1","vout":1,"scriptPubKey":"0014e8ac186c199972036ff599634916a44bd0f6ee96",
                "desc":"wpkh([6750c14c/84h/1h/0h/0/1]02bbbb)#aaaa1111","amount":0.5,"height":61}]}
            """.trimIndent()
        )
        val result = ScanResult.from(scan)
        assertEquals(5050.5000282, result.totalAmount, 0.00000001)
        assertEquals(2, result.utxos.size)
        assertEquals("b3f5", result.utxos[0].txid)
        assertEquals(50.0, result.utxos[0].amount, 0.00000001)
        assertEquals(
            "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
            result.utxos[0].address(BitcoinNetwork.MAINNET)
        )
    }

    @Test
    fun scannedAmountsAreSatoshisAndTheTotalIsTheirIntegerSum() {
        // The decimal text Core sends is parsed once into satoshis and the total
        // is a sum of those integers; the doubles the card shows are derived from
        // that sum and never accumulated themselves (versionCode 29).
        val scan = JSONObject(
            """
            {"success":true,"txouts":2,"height":102,"bestblock":"3999",
             "total_amount":0.30000001,
             "unspents":[
               {"txid":"a1","vout":0,"amount":0.1,"height":60},
               {"txid":"a2","vout":1,"amount":0.20000001,"height":61}]}
            """.trimIndent()
        )
        val result = ScanResult.from(scan)
        assertEquals(10_000_000L, result.utxos.first { it.txid == "a1" }.amountSats)
        assertEquals(20_000_001L, result.utxos.first { it.txid == "a2" }.amountSats)
        assertEquals(30_000_001L, result.totalAmountSats)
    }

    @Test
    fun aScanWithoutATotalSumsItsOutputsInSatoshis() {
        val scan = JSONObject(
            """
            {"success":true,"txouts":2,"height":102,
             "unspents":[
               {"txid":"a1","vout":0,"amount":0.1,"height":60},
               {"txid":"a2","vout":1,"amount":0.2,"height":61}]}
            """.trimIndent()
        )
        // 0.1 + 0.2 in doubles is 0.30000000000000004; in satoshis it is 0.3.
        assertEquals(30_000_000L, ScanResult.from(scan).totalAmountSats)
        assertEquals(0.3, ScanResult.from(scan).totalAmount, 1e-12)
    }

    @Test
    fun aTransactionWithZeroConfirmationsIsUnconfirmed() {
        // A reply that carries the keys but says `confirmations: 0` is not a
        // confirmed transaction; the old test asked only whether both keys were
        // absent (versionCode 29).
        val confirmed = JSONObject(
            """{"txid":"a1","vout":[],"vin":[],"confirmations":3,"blockhash":"bb"}"""
        )
        assertFalse(TxSummary.from(confirmed).inMempool)

        val zero = JSONObject("""{"txid":"a1","vout":[],"vin":[],"confirmations":0}""")
        assertTrue(TxSummary.from(zero).inMempool)

        val nullBlock = JSONObject(
            """{"txid":"a1","vout":[],"vin":[],"confirmations":0,"blockhash":null}"""
        )
        assertTrue(TxSummary.from(nullBlock).inMempool)
    }

    @Test
    fun aBroadcastReviewShowsWhatTheNodeSaysItWouldSend() {
        val decoded = JSONObject(
            """
            {"txid":"cc","version":2,"vsize":141,"weight":561,"locktime":0,
             "vin":[{"txid":"aa","vout":0}],
             "vout":[{"value":0.0004,"n":0,"scriptPubKey":{"address":"bcrt1qdest"}},
                     {"value":0.00009,"n":1,"scriptPubKey":{"address":"bcrt1qchange"}}]}
            """.trimIndent()
        )
        val accept = JSONObject(
            """{"txid":"cc","allowed":true,"vsize":141,"fees":{"base":0.00001}}"""
        )
        val review = BroadcastReview.from("02000000", decoded, accept)
        assertEquals("cc", review.txid)
        assertEquals(2, review.outputs.size)
        assertEquals("bcrt1qdest", review.outputs[0].address)
        assertEquals(49_000L, review.totalOutSats)
        assertEquals(1_000L, review.feeSats)
        assertEquals(141L, review.vsize)
        assertTrue(review.accepted)
        assertNull(review.rejectReason)
    }

    @Test
    fun aTransactionTheNodeWouldRefuseHasTheNodesReason() {
        val decoded = JSONObject("""{"txid":"cc","vout":[],"vin":[]}""")
        val accept = JSONObject(
            """{"txid":"cc","allowed":false,"reject-reason":"insufficient fee"}"""
        )
        val review = BroadcastReview.from("02000000", decoded, accept)
        assertFalse(review.accepted)
        assertEquals("insufficient fee", review.rejectReason)
        // A daemon that did not report a fee leaves it null rather than zero.
        assertNull(review.feeSats)
    }

    @Test
    fun parsesDescriptorInfo() {
        val info = DescriptorInfo.from(
            JSONObject(
                """{"descriptor":"wpkh(xpub/0/*)#f86jzy4u","checksum":"f86jzy4u","isrange":true,
                    "issolvable":true,"hasprivatekeys":false}"""
            )
        )
        assertEquals("wpkh(xpub/0/*)#f86jzy4u", info.descriptor)
        assertTrue(info.isRange)
        assertTrue(info.isSolvable)
        assertFalse(info.hasPrivateKeys)
    }

    @Test
    fun parsesPeerWithServicesAndFlag() {
        val peers = PeerInfo.list(
            JSONArray(
                """
                [{"id":3,"addr":"87.62.101.114:8333","addrBind":"87.62.101.114:8333",
                  "subver":"/Satoshi:31.1.0/","inbound":false,"pingtime":0.144,
                  "bytesrecv":1024,"bytessent":2048,"conntime":1795170000,"version":70016,
                  "services":"0000000000000409",
                  "servicesnames":["NETWORK","WITNESS","NETWORK_LIMITED","P2P_V2"],
                  "banscore":0.0,"permissions":[]}]
                """.trimIndent()
            )
        )
        assertEquals(1, peers.size)
        val peer = peers.first()
        assertEquals(3, peer.nodeId)
        assertEquals("/Satoshi:31.1.0/", peer.userAgent)
        assertEquals("NETWORK \u00b7 WITNESS \u00b7 NETWORK_LIMITED \u00b7 P2P_V2", peer.services)
        assertEquals(144.0, peer.pingMs, 0.001)
        assertEquals("87.62.101.114", peer.host)
        assertFalse(peer.banned)
    }
}
