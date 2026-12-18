package com.chesshelper.app

import com.chesshelper.app.analysis.GameAnalyzer
import com.chesshelper.app.analysis.MoveClass
import com.chesshelper.app.chess.Game
import com.chesshelper.app.chess.GameResult
import com.chesshelper.app.chess.Position
import com.chesshelper.app.coach.Coach
import com.chesshelper.app.engine.UciEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ChessCoreTest {

    private fun perft(p: Position, d: Int): Long =
        if (d == 0) 1 else p.legalMoves().sumOf { perft(p.play(it), d - 1) }

    @Test fun perftStart() {
        assertEquals(20L, perft(Position.start(), 1))
        assertEquals(8902L, perft(Position.start(), 3))
    }

    @Test fun perftKiwipete() {
        val p = Position.fromFen("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")
        assertEquals(48L, perft(p, 1))
        assertEquals(2039L, perft(p, 2))
        assertEquals(97862L, perft(p, 3))
    }

    @Test fun perftEndgameAndPromotions() {
        assertEquals(43238L, perft(Position.fromFen("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1"), 4))
        assertEquals(9467L, perft(Position.fromFen("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1"), 3))
    }

    @Test fun sanAndFenRoundTrip() {
        val g = Game()
        for (s in listOf("e4", "e5", "Qh5", "Nc6", "Bc4", "Nf6", "Qxf7#")) assertTrue(s, g.current.moveFromSan(s)?.let { g.play(it) } ?: false)
        assertEquals("Qxf7#", g.sans.last())
        assertEquals(GameResult.WHITE_WINS, g.result)
        assertEquals("checkmate", g.resultReason)
        val p = Position.fromFen("r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4")
        assertEquals(p.toFen(), g.current.toFen())
    }

    @Test fun coachSpotsForkAndFreeCapture() {
        // Knight fork of king and queen: Nc7+
        val p = Position.fromFen("r1b1kb1r/pp3ppp/8/1N6/8/8/PPP2PPP/R1BQKB1R w KQkq - 0 1")
        val ex = Coach.explainMove(p, p.moveFromSan("Nc7+")!!)
        println(ex.asText())
        assertTrue(ex.asText(), ex.reasons.any { it.startsWith("Fork") })
        val q = Position.fromFen("4k3/8/8/3q4/8/8/8/3QK3 w - - 0 1")
        val ex2 = Coach.explainMove(q, q.moveFromSan("Qxd5")!!)
        println(ex2.asText())
        assertTrue(ex2.reasons.first().contains("nothing can take back"))
    }

    private fun stockfish(): UciEngine? {
        val path = System.getenv("STOCKFISH_PATH") ?: listOf("/usr/games/stockfish", "/usr/bin/stockfish").firstOrNull { File(it).exists() }
        if (path == null || !File(path).exists()) return null
        return UciEngine(ProcessBuilder(path).redirectErrorStream(true).start())
    }

    @Test fun analyzeShortGameWithStockfish() {
        val engine = stockfish(); assumeTrue("stockfish not installed", engine != null)
        engine!!.use { e ->
            // A family-style game with a big blunder: 4...Nf6?? allows Qxf7#
            val g = Game()
            for (s in listOf("e4", "e5", "Bc4", "Nc6", "Qh5", "Nf6", "Qxf7#")) g.play(g.current.moveFromSan(s)!!)
            val rep = GameAnalyzer(e, depth = 12).analyze(g, "Dad", "Sara")
            for (m in rep.moves) println("${m.moveNumber}${if (m.white) "." else "..."}${m.san}  ${m.classification}  acc=${"%.0f".format(m.accuracy)}  best=${m.bestSan}\n   ${m.explanation.asText().replace("\n", "\n   ")}")
            println("White ${rep.white.accuracy} (${rep.white.estimatedRating})  Black ${rep.black.accuracy} (${rep.black.estimatedRating})")
            println(rep.summary)
            val nf6 = rep.moves[5]
            assertEquals(MoveClass.BLUNDER, nf6.classification)
            assertTrue(nf6.bestSan, nf6.bestSan in setOf("g6", "Qe7", "Qf6"))  // any move that stops Qxf7#
            assertTrue(nf6.explanation.asText().contains("Qxf7#"))
            assertTrue(rep.white.accuracy > rep.black.accuracy)
        }
    }

    @Test fun analyzeLongerGame() {
        val engine = stockfish(); assumeTrue("stockfish not installed", engine != null)
        // Morphy's Opera Game, 1858
        val moves = "e4 e5 Nf3 d6 d4 Bg4 dxe5 Bxf3 Qxf3 dxe5 Bc4 Nf6 Qb3 Qe7 Nc3 c6 Bg5 b5 Nxb5 cxb5 Bxb5+ Nbd7 O-O-O Rd8 Rxd7 Rxd7 Rd1 Qe6 Bxd7+ Nxd7 Qb8+ Nxb8 Rd8#"
        engine!!.use { e ->
            val g = Game()
            for (s in moves.split(" ")) assertTrue(s, g.play(g.current.moveFromSan(s) ?: error("bad SAN $s")))
            val t0 = System.currentTimeMillis()
            val rep = GameAnalyzer(e, depth = 14).analyze(g, "Morphy", "Allies")
            println("analysis took ${System.currentTimeMillis() - t0} ms")
            for (m in rep.moves) println("${m.moveNumber}${if (m.white) "." else "..."}${m.san}  ${m.classification}  acc=${"%.0f".format(m.accuracy)} best=${m.bestSan} :: ${m.explanation.headline} | ${m.explanation.reasons.firstOrNull()}")
            println("Morphy ${"%.1f".format(rep.white.accuracy)}% ~${rep.white.estimatedRating}  Allies ${"%.1f".format(rep.black.accuracy)}% ~${rep.black.estimatedRating}")
            println("Opening: ${rep.opening}\n${rep.summary}")
            println("Key: " + rep.keyMoments.joinToString { it.san + " " + it.classification })
            assertEquals("1-0", rep.result)
            assertTrue(rep.white.accuracy > rep.black.accuracy)
        }
    }
}
