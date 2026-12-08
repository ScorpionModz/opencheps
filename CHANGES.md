# 0.7.0 - screen reading audit: board detector and piece classifier fixed

Found by drawing whole games as pixels (`tools/VisionGameCheck.java`) and running the REAL detector + classifier on them. Numbers are on synthetic boards (crude piece shapes, yellow last-move highlight), before -> after:

| Problem | Effect | Fix |
|---|---|---|
| Board detector settled 8-26 px off when many pieces are on the board (its first score is flat over about +-1/3 square and the old final alignment was limited to that same range). | Every sample point shifted; with the detector in the loop only 35 % of frames could be followed. | New `alignByProfiles`: the 7 interior grid lines are evenly spaced peaks in the edge profile of rows / columns; piece edges are not periodic, so pieces cannot fool it. Detector test (120 random layouts/themes/clutter): **25 -> 120 correct**, worst error 26 -> 2 px; noise and UI clutter still rejected. |
| The piece that just moved stands on the highlighted square. The highlight brightens the background, so a black pawn there was read as a WHITE king (colour decided from absolute brightness). | Wrong piece on every move in some apps. | Colour judged against the square's own background when it is highlighted; template matching removes the background difference (`shiftedDistance`). |
| A thin white king / queen with dark outlines has a brightness exactly between "white piece" and "black piece". | King read as a black pawn after it moved. | When the brightness cue is unsure the better SHAPE match decides the colour. |
| King / queen only have a template on the square colour they start on; after crossing to the other colour they were read as pawn / rook. | Same. | The first time the move tracker confirms a piece kind on a square colour with no template, the classifier learns one (`learnMissingTemplates`). |

Whole synthetic games, real detector in the loop: frames followed **35 % -> 100 %** (820/820), squares right 89.9 % -> 99.97 %, board position exact on 820/820 frames.

Also: `versionName` was still 0.5.0 -> 0.7.0.

New checks: `tools/VisionGameCheck.java` (run with `-Ddetect=true` to include the detector), `tools/DetectorCheck.java`.

## Honest limits of this audit
* All of this is synthetic: crude shapes, flat colours. Real apps have shaded pieces, coordinates, animations and themes I have not seen. The logic is principled (background-relative), but real accuracy needs your phone; if a theme still misreads, tell me which pieces and I will fix the classifier for it.
* Android code (service, overlay, main screen) is read and type-checked for the symbols I touched, not run.

---

# 0.6.1 - Stockfish and the built-in engine work together (`HybridEngine`)
* QUICK: the built-in engine answers in ~150 ms so an arrow shows at once ("quick - refining...").
* FINAL: Stockfish's full-time answer replaces it. (Not averaged / voted: Stockfish is far stronger.)
* SAFETY NET: if Stockfish errors, dies or names a move that is not legal in the tracked position, the built-in move is used; a crashed Stockfish is restarted.
* Check: `tools/HybridCheck.java` (quick-before-final order, illegal move rejected, crash fallback, no-Stockfish, mated position, abort reaches both). Real Stockfish still not run here.

# OpenCheps 0.5.0 -> 0.6.0 (works without libstockfish.so, knows what the opponent played)

## What changed
| Request | Change |
|---|---|
| No `libstockfish.so` (too big to commit) | New **built-in Java engine** (`BuiltinEngine`): iterative deepening, alpha-beta/PVS, transposition table, quiescence, null-move, LMR, killer/history ordering, tapered eval with pawn structure. The service tries Stockfish first and silently falls back to it (status line says "Built-in engine"); it also falls back if Stockfish crashes on restart. With the real `libstockfish.so` nothing changes. |
| Move choice must be smart / never rubbish | The engine only ever sees a position the tracker has proven legal, and now also gets the **move list since the start of tracking** (`position fen <base> moves ...`), so repetition and the 50-move rule are known (it will not walk into a draw by repetition when ahead). |
| Know what the opponent played | `ChessRules.explainMoves` returns the actual moves, not just the end position. The panel shows `Opponent played Nf6` and your best move as `Nf3  g1→f3  +0.31` (SAN + squares). Works when the bot answers before the next frame (up to 3 plies). |
| (bug found by the new simulation) wrong-turn guess gave a wrong turn | After a re-sync whose turn was guessed, a 3-ply "coincidence" (White Nf3, Black ...e5, White Ng1) beat the true 1-ply explanation (Black ...e5) and flipped the side to move. New `ChessRules.explainEither`: the **shortest** explanation wins for either side to move. |
| Stale analysis | When the screen changes the running search is aborted (`abortSearch`, UCI `stop`) instead of finishing its think time; `bestmove` without an `info` line (stopped early) is still read; `stop()` no longer blocks behind a running search; no engine restart after the service is destroyed. |

## Checked here (desktop JVM; Stockfish and Android NOT available)
Run them from the repo root (each file's header has the exact javac/java lines):
* `tools/ChessRulesCheck.java` - perft + explain: all pass.
* `tools/EngineCheck.java` - built-in engine move generator = ChessRules on 6 perft positions (incl. Kiwipete, promotions, en passant); finds mate in 1, mate in 2, smothered mate, a fork, takes a hanging queen, promotes; returns nothing when mated/stalemated; mate score convention matches Stockfish's; never played an illegal move in 200+ searched positions; beat a random mover 10-0.
* `tools/GameSimCheck.java` - whole games through the same tracking logic as the service: You = built-in engine, opponent = random/weak engine, White **and** Black at the bottom, frames taken after 1, 2 or 3 plies (bot answered first), one-square piece misreads on 12-25 % of frames. Verified on every one of your turns: tracked placement and side to move equal the real game, the game record replays to the tracked position, the opponent's last move is reported correctly, the engine's move is legal. About 90 games / 4,500 plies over several seeds, with castling, promotions, captures, mates; plus en passant, both castlings, promotion with capture, under-promotion, a 5-ply jump (must be reported, not mis-read), wrong turn guess, misread moved knight.
* `tools/StockfishProtocolCheck.java` - `StockfishEngine` against a fake UCI script: `position fen ... moves ...` is sent, scores/mate parsed, `bestmove (none)`, `stop`, bestmove-without-info, prompt `stop()`.
* `tools/VisionCheck.java` - unchanged, still passes.

## NOT checked (needs your phone / the real binary)
* The Android code (service, overlay) still was not built or run here; it was only type-checked against stubs for the symbols this change touches. Build with your CI.
* Real Stockfish 18 was never run; only the protocol handling was tested against a fake.
* Speed of the built-in engine on a phone: ~1.6 M nodes/s on this desktop; expect several times slower on a Kirin 710 (still far more than needed for 1.5 s). Its strength is "club level", not Stockfish level.
* Screen reading is unchanged: knight/pawn misreads on real themes, highlight colours, etc.

## Still limited
* If the screen cannot be explained by <= 3 plies (you looked away for many moves) the app re-syncs from the screen; the move record then restarts, and the opponent's last move is unknown until the next move.
* Draws by repetition are only known to the engine for moves seen since tracking began.

---

# OpenCheps 0.4.0 -> 0.5.0 (your move only, sync, typed start position)

## What changed
| Request | Change |
|---|---|
| Only your move, only on your turn | One green arrow while it is your turn. Nothing is drawn on the bot's turn; the app keeps watching the board. Arrows come down the moment the screen stops matching (no stale arrow after you move), and an engine answer that arrives after the position moved on is thrown away. |
| Out of sync after a fast bot reply | New `ChessRules` (pure Java, perft-tested). Each confirmed screen change is explained by replaying 1-3 legal moves from the tracked position, so "you moved + bot already answered" is followed exactly. It also fixes castling rights and en passant, and repairs a one-square piece-type misread (knight read as pawn) when a legal move explains the rest. |
| Turn from the board itself | After a forced re-sync: a side in check must be on move; otherwise the last-move highlight (one empty + one occupied square with a different background) shows who just moved; otherwise arrows stay off until a move shows the turn, or until nothing moved for 3 s (then it assumes your turn and says so on the panel). |
| Hide 2nd/3rd arrows, lock one move | Slider removed, `Prefs.multiPv()` always 1, engine MultiPV 1, only one arrow built. |
| Start mid-game | Main screen: paste/type a FEN, Save, Start. The app waits until the screen matches it (either orientation), then tracks from there. Used once. |
| (side effect) | Template matching may now use a template from the other square colour for piece kinds that have none on this colour (a king, a queen, or any kind after a mid-game start). |

## Checked here (desktop JVM, no Android)
* `tools/ChessRulesCheck.java`: perft on 5 standard positions (start d4 = 197281, Kiwipete d3 = 97862, ...), 1-ply and 2-ply explain, misread repair, FEN round trip: all pass.
* `tools/VisionCheck.java` (synthetic boards, Android `Bitmap`/`Log` stubbed): bootstrap from a typed mid-game FEN, refusal of a FEN that isn't on screen, classification after a move, king crossing square colour, highlight cue (white / black / ambiguous), start + 1.e4 with Black at the bottom.

## NOT checked (needs your phone)
* The Android code (service, overlay, main screen) was only syntax/type-checked against missing SDK classes; it was not built or run. Build with your usual CI.
* The highlight cue was only tested on synthetic boards, not on your chess app's real highlight colours.
* Knight/pawn mix-ups: still template matching (see "Still limited").

## Still limited
* A real piece classifier needs training images from your chess app.
* A piece kind with no template (e.g. no queen on the board at a typed start, then a promotion to queen) can't be recognised until it is seen.
* Typed start: the screen must show exactly that position, with no move-dot or highlight artefacts on empty squares.

---

# OpenCheps 0.3.0 -> 0.4.0 (analysis + fixes)

Everything below was found from the two screenshots + the source, and the vision
parts were checked on those screenshots on a desktop JVM. The Android-only parts
(overlay, capture service) could not be run here - see "Needs a test on your phone".

## What was going wrong

| # | Symptom you saw | Root cause | Fix |
|---|---|---|---|
| 1 | Screenshot 1: stuck on "Show the STARTING position to calibrate" | You play Black, the bot has already played 1.e4, so the start position is never on screen. Calibration only accepted the pure start position. | `PieceClassifier.tryBootstrap` now also accepts start + 1 White move, and start + White move + Black reply (421 known positions, matched by which squares are occupied). Verified on screenshot 1: Black at bottom, 1.e4, Black to move. |
| 2 | Green/amber frame too small (x 20..705 instead of 0..720) and every square sampled off-centre | Your board fills the full screen width. `BoardDetector` used `cell*8` with an integer cell on a 143 px work image: it could only try 136 px or 144 px and 144 > 143 was rejected, so it picked 136 (-5%). It also refused boards touching the image edge. | Detector rewritten: any integer side, edge-touching boards allowed, search at capture resolution, final alignment on the 14 interior grid lines. Error on both screenshots: <= 1 px (was ~35 px). Synthetic test: 3/120 misses vs 12/120 before. |
| 3 | Arrows drawn one rank too low (d2d4 appeared as d1->d3) | The overlay window is not at screen (0,0) on phones with a notch/status bar (about 80 px here); arrows are computed in screen pixels. | `ArrowOverlayView.onDraw` translates by `-getLocationOnScreen()`, and the window asks for `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`. |
| 4 | Screenshot 2: "Position unclear - 10 changed", arrows frozen on the opening moves | MediaProjection captures YOUR OWN overlay. Arrows over d1/d2/d3/e1/e2/e3 made Qd2, d1, d3, e2 read as pawns (5 wrong squares on screenshot 2, all under arrows). The grid never matched again, and stale arrows stayed up. | While arrows are up the service only watches for "did a square change?"; if yes it hides the overlay ~130 ms, grabs a clean frame, restores. Arrows/eval are cleared as soon as the screen stops matching. |
| 5 | (latent) every move after an instant bot reply stays "unclear" for ~2 s | Bot reply arrives before the user's move was confirmed -> 4 changed squares -> forced re-sync only after 5 identical frames. | Re-sync after 3 identical frames. |
| 6 | (latent) change-detection could go blind | `frameChangeThreshold` was `2 x max` noise between empty squares; one yellow last-move highlight (very common) inflated it above the size of a pawn appearing, so real moves were ignored. | Median-based threshold. White/black brightness is now compared per square colour. |
| 7 | (latent) engine never castles | FEN always had castling `-`. | Rights inferred from king/rook on home squares. |
| 8 | (latent) engine crash after a misread | Illegal positions (side not to move in check) were sent to Stockfish; if the process died, `readLine()==null` was treated as "no legal move" forever. | Illegal positions rejected before the engine; dead engine detected and restarted; failed FEN is retried. `ucinewgame` only once. |
| 9 | (latent) crashes | `START_STICKY` + `intent.getIntExtra` on a null intent; `ArrayList` mutated on the worker thread while `onDraw` iterates it. | `START_NOT_STICKY` + null guard; immutable snapshot list. Panel wiring retries until the overlay service is up. |

## About libstockfish.so
Not needed in the repo. `.gitignore` already excludes it and the CI workflow
downloads + SHA-256-checks Stockfish 18 into `jniLibs/<abi>/` on every build, so
the 114 MB file never has to be committed (GitHub rejects files > 100 MB anyway).
For a local build, copy it to `app/src/main/jniLibs/arm64-v8a/libstockfish.so`.

## Needs a test on your phone
* Clean-frame blink: with arrows up you may see the overlay blink for ~0.1 s when
  something on the board changes. Tune `CLEAN_SETTLE_MS` in `ScreenCaptureService`
  (raise if arrows still appear in analysed frames, lower to blink less).
* When asked "Start recording or casting?" choose **Entire screen** (not "A single app").
* Arrow position fix (3) is based on measuring your screenshot; confirm arrows now
  start/end in the middle of the right squares.

## Still limited (unchanged)
* Template matching with raw pixels: expect the odd knight/pawn mix-up (repair logic
  covers the moving piece only). A small CNN is the real fix.
* Calibration needs the start position, or the position after at most one move per side.
  If you launch mid-game you must recalibrate on a new game.
* Whose turn it is after a forced re-sync is assumed to be yours.
* en-passant square is never set.
