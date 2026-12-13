import android.content.Context;
import com.opencheps.engine.Pv;
import com.opencheps.engine.StockfishEngine;

import java.io.File;
import java.nio.file.*;
import java.util.*;

/**
 * Checks StockfishEngine's UCI handling against a FAKE engine script (no real Stockfish needed):
 *   javac -d /tmp/ocs -sourcepath tools/stubs:app/src/main/java tools/StockfishProtocolCheck.java
 *   java -cp /tmp/ocs StockfishProtocolCheck
 */
public class StockfishProtocolCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("fakesf").toFile();
        File log = new File(dir, "cmds.log");
        File bin = new File(dir, "libstockfish.so");
        // fake UCI engine: logs every command; "go" -> info line + bestmove (waits for "stop" when movetime >= 5000)
        String script = "#!/usr/bin/env python3\n" +
            "import sys, time, select\n" +
            "log = open(r'" + log.getAbsolutePath() + "', 'a')\n" +
            "mode = 'normal'\n" +
            "for line in sys.stdin:\n" +
            "    line = line.strip()\n" +
            "    log.write(line + '\\n'); log.flush()\n" +
            "    if line == 'uci': print('id name FakeFish'); print('uciok'); sys.stdout.flush()\n" +
            "    elif line == 'isready': print('readyok'); sys.stdout.flush()\n" +
            "    elif line.startswith('position'): last = line\n" +
            "    elif line.startswith('go'):\n" +
            "        if 'matefen' in last: print('info depth 5 multipv 1 score mate 3 nodes 10 pv e2e4 e7e5'); print('bestmove e2e4 ponder e7e5')\n" +
            "        elif 'nonefen' in last: print('bestmove (none)')\n" +
            "        elif 'quickstop' in last:\n" +
            "            # wait for stop, then answer WITHOUT any info line\n" +
            "            for l2 in sys.stdin:\n" +
            "                log.write(l2); log.flush()\n" +
            "                if l2.strip() == 'stop': break\n" +
            "            print('bestmove d2d4')\n" +
            "        else: print('info depth 12 multipv 1 score cp -37 nodes 999 pv g1f3 d7d5'); print('bestmove g1f3 ponder d7d5')\n" +
            "        sys.stdout.flush()\n" +
            "    elif line == 'quit': break\n";
        Files.write(bin.toPath(), script.getBytes());
        bin.setExecutable(true);
        Context.nativeDir = dir; Context.filesDir = dir;

        StockfishEngine e = new StockfishEngine();
        e.start(new Context());
        String start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
        List<Pv> r = e.topMoves(start, Arrays.asList("e2e4", "e7e5"), 100, 1);
        check("normal answer parsed", r.size() == 1 && r.get(0).uci.equals("g1f3") && r.get(0).cp == -37 && !r.get(0).mate, r.isEmpty() ? "empty" : r.get(0).uci + " " + r.get(0).cp);
        String cmds = new String(Files.readAllBytes(log.toPath()));
        check("position sent with base FEN + moves", cmds.contains("position fen " + start + " moves e2e4 e7e5"), "");
        check("go movetime sent", cmds.contains("go movetime 100"), "");
        check("no history -> plain position fen", e.topMoves(start, 100, 1).size() == 1 && cmds.contains("setoption name MultiPV value 1"), "");

        r = e.topMoves("matefen 8/8/8/8/8/8/8/K6k w - - 0 1", null, 100, 1);
        check("mate score -> cp 100000-3, mate flag", r.size() == 1 && r.get(0).mate && r.get(0).cp == 99997, r.isEmpty() ? "empty" : "" + r.get(0).cp);
        r = e.topMoves("nonefen", null, 100, 1);
        check("bestmove (none) -> empty list (no legal move)", r.isEmpty(), "");

        // abort: engine answers only after 'stop', and with no info line -> still returns the bestmove
        final List<Pv>[] res = new List[1];
        Thread t = new Thread(() -> { try { res[0] = e.topMoves("quickstop " + start, null, 60000, 1); } catch (Exception ex) { ex.printStackTrace(); } });
        long t0 = System.currentTimeMillis();
        t.start();
        Thread.sleep(300);
        e.abortSearch();
        t.join(5000);
        long dt = System.currentTimeMillis() - t0;
        check("abortSearch ends a long search quickly", !t.isAlive() && dt < 4000, dt + " ms");
        check("aborted search without info still returns bestmove", res[0] != null && res[0].size() == 1 && res[0].get(0).uci.equals("d2d4"), "");

        // stop() while idle must not hang, and must not block behind a search
        long s0 = System.currentTimeMillis();
        e.stop();
        check("stop() returns promptly", System.currentTimeMillis() - s0 < 3000, "");
        // A binary that dies at once (e.g. illegal instruction) must give a clear error, fast - and leave nothing running
        File dead = Files.createTempDirectory("deadsf").toFile();
        File deadBin = new File(dead, "libstockfish.so");
        Files.write(deadBin.toPath(), "#!/bin/sh\nexit 132\n".getBytes());
        deadBin.setExecutable(true);
        Context.nativeDir = dead; Context.filesDir = dead;
        StockfishEngine d = new StockfishEngine();
        long t1 = System.currentTimeMillis();
        String msg = "";
        try { d.start(new Context()); } catch (Exception ex) { msg = String.valueOf(ex.getMessage()); }
        long dt1 = System.currentTimeMillis() - t1;
        check("dead binary: clear error, with the exit code, within 3 s", msg.contains("132") && dt1 < 3000, dt1 + " ms: " + msg);
        d.stop();
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
