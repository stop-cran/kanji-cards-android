package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.DomainFingerprint
import io.github.stopcran.kanji.core.content.DomainFingerprint.Column

/**
 * Committed synthetic `f1` vector (#165 §2.4). JVM, Robolectric and instrumented API 29/35 runs must all reproduce
 * [E_HEX] and [FP]; any difference blocks Phase B. Covers every tag, non-ASCII sorting and dependency deduplication.
 */
object FingerprintVector {
    val input = DomainFingerprint.Input(
        domain = DomainFingerprint.COUNTERS,
        source = "Owner/Repo",
        branch = "main",
        epochs = listOf(2L, 10L),
        dependencies = listOf(
            DomainFingerprint.Dependency("counter-card", "時間-1", true),
            DomainFingerprint.Dependency("article", "articles/counters.md", true),
            DomainFingerprint.Dependency("counter-card", "z", false),
            DomainFingerprint.Dependency("article", "articles/counters.md", true),
        ),
        rows = listOf(
            DomainFingerprint.Row(
                listOf("owner/repo", "本"),
                listOf(Column.Str("owner/repo"), Column.Str("本"), Column.Null, Column.Int64(-1), Column.Bool(true), Column.Real(0.1)),
            ),
            DomainFingerprint.jsonRow("owner/repo", "Z", "{\"id\":\"Z\"}", 0),
            DomainFingerprint.jsonRow("owner/repo", "a", "{}", 1),
        ),
    )

    const val E_HEX =
        "00000000000000026631000000000000000163000000000000000a6f776e65722f7265706f00000000000000046d61696e" +
            "00000000000000020000000000000001320000000000000002313000000000000000030000000000000003000000000000000761" +
            "727469636c65000000000000001461727469636c65732f636f756e746572732e6d640000000000000001310000000000000003" +
            "000000000000000c636f756e7465722d6361726400000000000000017a000000000000000130000000000000000300000000000000" +
            "0c636f756e7465722d636172640000000000000008e69982e996932d310000000000000001310000000000000003000000000000" +
            "000453000000000000000a6f776e65722f7265706f5300000000000000015a53000000000000000a7b226964223a225a227d4900" +
            "0000000000000130000000000000000453000000000000000a6f776e65722f7265706f530000000000000001615300000000000000" +
            "027b7d49000000000000000131000000000000000653000000000000000a6f776e65722f7265706f530000000000000003e69cac4e" +
            "4900000000000000022d314200000000000000013152000000000000001033666239393939393939393939393961"
    const val FP = "f80cef4672acf7aad34327abf132793bf408cfd44c51fdb0462a7532fc25015b"
}
