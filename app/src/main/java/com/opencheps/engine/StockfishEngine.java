package com.opencheps.engine;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;

public class StockfishEngine implements Engine {

    private static final String TAG = "OC/Engine";

    private Process proc;
    private BufferedWriter in;
    private BufferedReader out;
    private volatile boolean ready;
    private volatile int currentMultiPv = 0;

    public synchronized void start(Context ctx) throws Exception {
        if (ready) return;
        ApplicationInfo ai = ctx.getApplicationInfo();
        File bin = new File(ai.nativeLibraryDir, "libstockfish.so");
        if (!bin.exists()) {
            throw new RuntimeException("Stockfish native lib missing at " + bin);
        }

        ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath());
        pb.redirectErrorStream(true);
        pb.directory(ctx.getFilesDir());
        proc = pb.start();
        // A binary that cannot run on this CPU dies at once: say so instead of waiting for a timeout.
        try { Thread.sleep(120); } catch (InterruptedException ignored) {}
        try {
            int code = proc.exitValue();
            throw new RuntimeException("Stockfish exited at start (code " + code
                    + (code == 132 || code == 4 ? ", illegal instruction: this CPU cannot run this build" : "") + ")");
        } catch (IllegalThreadStateException stillRunning) { /* good: it is running */ }

        in = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream()));
        out = new BufferedReader(new InputStreamReader(proc.getInputStream()));

        send("uci");
        waitFor("uciok", 6000);
        // 3 threads + 24 MB hash: stronger winning lines without the old 48 MB OOM risk.
        // NNUE nets already use a lot of RAM; a phone running a chess app has little spare.
        send("setoption name Threads value 3");
        send("setoption name Hash value 24");
        send("setoption name Move Overhead value 50");
        send("setoption name UCI_LimitStrength value false");
        send("setoption name Ponder value false");
        setMultiPv(1);
        send("ucinewgame");
        send("isready");
        waitFor("readyok", 6000);
        ready = true;
        Log.i(TAG, "Stockfish 18 ready: " + bin.getAbsolutePath());
    }

    private void setMultiPv(int n) throws Exception {
        if (n != currentMultiPv) {
            send("setoption name MultiPV value " + n);
            currentMultiPv = n;
        }
    }

    @Override public String name() { return "Stockfish"; }

    public synchronized List<Pv> topMoves(String fen, int movetimeMs, int multiPv) throws Exception {
        return topMoves(fen, null, movetimeMs, multiPv);
    }

    /** Ask the running search to stop now (its bestmove line still arrives and is read normally). */
    @Override public void abortSearch() {
        try { send("stop"); } catch (Exception ignored) {}
    }

    @Override
    public synchronized List<Pv> topMoves(String fen, List<String> moves, int movetimeMs, int multiPv) throws Exception {
        if (!ready) throw new IllegalStateException("engine not started");
        setMultiPv(multiPv);
        // base position + the moves played since: the engine then knows about repetitions
        // and the 50-move rule, which a bare FEN cannot tell it.
        StringBuilder pos = new StringBuilder("position fen ").append(fen);
        if (moves != null && !moves.isEmpty()) {
            pos.append(" moves");
            for (String m : moves) pos.append(' ').append(m);
        }
        send(pos.toString());
        send("go movetime " + movetimeMs);

        String[] bestByIdx = new String[multiPv + 1];
        int[] cpByIdx = new int[multiPv + 1];
        boolean[] mateByIdx = new boolean[multiPv + 1];

        String line;
        boolean gotBestmove = false;
        String bestmoveTok = null;
        while ((line = out.readLine()) != null) {
            if (line.startsWith("bestmove")) {
                gotBestmove = true;
                String[] bt = line.split("\\s+");
                if (bt.length > 1) bestmoveTok = bt[1];
                break;
            }
            if (!line.startsWith("info ") || !line.contains(" pv ")) continue;
            int idx = 1; int cp = 0; boolean mate = false;
            String[] tok = line.split("\\s+");
            String pvMove = null;
            for (int i = 0; i < tok.length - 1; i++) {
                switch (tok[i]) {
                    case "multipv": idx = parseSafe(tok[i + 1], 1); break;
                    case "cp":      cp  = parseSafe(tok[i + 1], 0); break;
                    case "mate":    int m = parseSafe(tok[i + 1], 0);
                                    mate = true;
                                    cp = m > 0 ? 100000 - m : -100000 - m;
                                    break;
                    case "pv":      pvMove = tok[i + 1]; break;
                    default: break;
                }
            }
            if (pvMove != null && idx >= 1 && idx <= multiPv) {
                bestByIdx[idx] = pvMove;
                cpByIdx[idx] = cp;
                mateByIdx[idx] = mate;
            }
        }
        // readLine() == null means the engine process died (e.g. it choked on an illegal
        // position). Report that instead of silently returning "no moves" forever.
        if (!gotBestmove) throw new java.io.IOException("engine process ended");
        // a search stopped before its first info line still names a move
        if (bestByIdx[1] == null && bestmoveTok != null && bestmoveTok.length() >= 4
                && !bestmoveTok.startsWith("(")) {
            bestByIdx[1] = bestmoveTok;
        }
        List<Pv> result = new ArrayList<>();
        for (int i = 1; i <= multiPv; i++) {
            if (bestByIdx[i] != null) result.add(new Pv(bestByIdx[i], cpByIdx[i], mateByIdx[i]));
        }
        return result;
    }

    private int parseSafe(String s, int dflt) {
        try { return Integer.parseInt(s); } catch (Exception e) { return dflt; }
    }

    @Override public void stop() {
        ready = false;
        // not under the engine monitor: a search in progress holds it until bestmove
        try { send("stop"); send("quit"); } catch (Exception ignored) {}
        synchronized (this) {
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            if (proc != null) proc.destroy();
            proc = null;
        }
    }

    private final Object writeLock = new Object();

    private void send(String cmd) throws Exception {
        synchronized (writeLock) {
            if (in == null) return;
            in.write(cmd);
            in.write("\n");
            in.flush();
        }
    }

    private void waitFor(String token, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String line;
        while (System.currentTimeMillis() < deadline && (line = out.readLine()) != null) {
            if (line.contains(token)) return;
        }
        String died = "";
        try { died = " (process exited with code " + proc.exitValue() + ")"; } catch (Exception stillRunning) { }
        throw new RuntimeException("Timed out waiting for: " + token + died);
    }
}
