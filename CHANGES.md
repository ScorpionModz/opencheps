# 0.12.0 - game speed: Bullet / Blitz / Classic

Reported: in timed games (1 min) the engines do not give the move in time.

## Where the time went (worst case, from the opponent's move to the arrow)
| step | before | now: Bullet |
|---|---|---|
| finding the change (polling) | up to 420 ms | up to 110 ms |
| confirming it (a second identical frame) | another 420 ms | 60 ms |
| first quick arrow, then the real one | quick Carballo 150 ms, then 1.5 s slider (+350 ms for Carballo) | one answer: 250 ms Stockfish / 450 ms Carballo |
| "keep thinking", which can change the arrow | up to 9 s | off |
| **total** | **~1.1 s first arrow, ~2.8 s final arrow** | **~0.5 s (Stockfish) / ~0.7 s (Carballo)** |

## What changed
* **Game speed profiles** (`Pace`): **Bullet** (1-2 min), **Blitz** (3-5 min), **Classic** (default = exactly the old behaviour). Selectable on the main screen and **on the floating panel (gear button -> Game)** so you can switch between games without leaving the chess app.
  * Bullet / Blitz: fixed short think times (the slider is ignored and greyed out), ONE stable answer: no quick-then-better arrow and no "keep thinking", so the arrow never changes under your hand.
  * Polling is 110 ms (Bullet) / 180 ms (Blitz) / 420 ms (Classic); **while a change waits for its confirming frame every profile polls every 60 ms**.
* The confirmation by two identical frames is **kept** on purpose: a piece that is still sliding passes through legal squares, and following a single frame could accept the wrong move and leave the side to move wrong.
* `HybridEngine.setQuickPhase`: the quick phase can be off; the safety net (Carballo's move if Stockfish fails or names an illegal move) is then computed on demand, so skipping it costs nothing in safety.

## Honest limits
* The app **does not read the clock** from the screen: choose the speed yourself.
* Shorter thinking costs some quality. Measured on 22 positions from real games on a desktop (`tools/StrengthStudy.java`, not part of the suite): Carballo at 120-250 ms chose the same move as a 3 s search in 77-82 %, at 450-1850 ms in 73 %, and the number of clearly worse moves was 0-1 positions at every budget - too few positions to show a trade-off. A phone is several times slower than the desktop. Stockfish at 250 ms is far stronger than Carballo at 450 ms: **for Bullet prefer Stockfish** when it is in your build.
* "Win fast": engines already choose the shortest forced mate when they see one. What decides a one-minute game is the delay before the arrow (above) and your own time to play the move.
* Not run on a device; the service changes are type-checked and the timing logic is tested through `PaceCheck` (profile table, latency bounds, engine with the quick phase off).

---

# 0.11.0 - works in the middle of a game: no more "recalibrate" failures; Carballo keeps thinking

Reported: while playing it sometimes fails to recalibrate / shows errors, and the user then loses the game.

## Why it failed (found in the code)
1. **Recalibrate (and changing colour) wiped everything the app had learned about the pieces** and then demanded the *starting position* - impossible in the middle of a game, so it errored every time.
2. **Nothing was remembered between sessions**: if Android closed the service, the next start needed the starting position again.
3. **One strict re-sync**: any misread square or a popup over the board made it give up with "Position unclear (recalibrate?)", which sent you straight back to (1).
4. Only ONE misread piece type was tolerated while following a move.

## Fixes
* **The app remembers how your board looks** (saved after the first calibration and when it learns more; refused if the board theme differs, a different app, or the file is damaged). After that it can **start in the middle of a game** and join it where it stands.
* **Recalibrate is soft**: it re-reads the board and re-synchronises without forgetting anything. Only a second press within 20 s while that is not working escalates to a full recalibration. Changing the colour does the same.
* **The classifier is complete from the first move**: kings and queens only appear on one square colour in the starting position, so they were misread the first time they stepped onto the other (this was the main reason mid-game reads failed: 13/34 exact). Missing templates are now synthesised by moving the piece onto the other background -> 31/31 exact, 0 wrong. The re-read also uses "each side has exactly one king".
* **Self-healing tracking**: follows a move even with 2 misread piece types; a screen that differs from the tracked position only by types is ignored as noise (a move always empties a square); ambiguous explanations are refused instead of guessed; a re-sync uses the known position to repair misreads; **a popup that covers pieces is waited out** instead of being adopted (needs 2+ missing pieces to trigger); an upside-down board (wrong colour chosen) is recognised in early/middle game.
* **Types the app only READ from the screen are correctable** (after a re-sync, a promotion), by 2 identical frames - or 4 for a type that was already corrected once; types verified by following moves are never overwritten by the screen. These squares are re-read every frame (the classifier's cache used to hand a wrong adopted type back as "confirmed", so it could never be corrected).
* **Calm messages**: transient trouble is amber "Re-reading the board..." (no more "recalibrate?"); only after 7 s does it say "Can't read the board - is something covering it?". Static-screen retries use the idle tick.
* Carballo / Stockfish name no move in a dead-drawn position (K v K): the app now names a legal move instead of "No legal move".

## Engine: "Keep thinking while I decide" (both engines, on by default, switch on the main screen)
After the first arrow the engine goes on analysing the same position for 4x the think time (2.5-9 s, aborted the moment the board changes) and the arrow changes only if a deeper search finds something else: never gives up a forced mate, never accepts a longer mate, changes the arrow at most twice per position. The evaluation refreshes without redrawing the arrow.
Not measured: Elo gain. Not done (candidates): opening book, pondering on the opponent's time, bigger hash.

## Tests (all pass; the full suite takes ~6 min)
* `ResyncCheck` (pure, ~1,200 positions from real games): prior repairs 1-4 type misreads; real moves never look like noise; resume without a prior; no wrong "upside-down" calls; popup-hidden pieces refused; 2 misreads on top of a move followed to the TRUE position; TypeTrust bookkeeping.
* `ResumeCheck` (real theme, pixel level): saved calibration + brand-new classifier at ~130 mid-game positions: 124-127 exact, 0-1 wrong; garbage / truncated / corrupted saves refused; another theme rejected (distance 0.26 vs 0.00).
* `MidGameCheck` (real theme, pixel level): plain play, misreads that persist, a popup over 6 squares, Recalibrate pressed mid-game, and all mixed: 100 % of plies right.
* `DeepenCheck`: policy table, 2,000 random results never change the arrow more than twice, abort mid-deepening.
* Measured while tuning, for the record: the first "upside-down" rule (4 pawns, score < -12) made 27 wrong calls in 7,897 boards; the shipped rule (8 pawns, 20 pieces, score < -20) made 0 in 4,721.

## Not verified here
No device. The service changes (resume, soft recalibrate, noise / correction, deepening) are type-checked and their logic is tested through the pure classes and a mirror of the flow, but the Android loop itself was never run. Real Stockfish was not run. Synthetic and real-theme renderings are my own (from your screenshot), not other apps' themes.

---

# 0.10.2 - CI failed on "pill_black_bg / pill_white_bg does not exist"

Cause: 0.10.0 deleted `pill_white.xml` and `pill_black.xml` and the colours they used. Copying a new zip over an existing repo does NOT delete files the new version removed, so the two old drawables stayed and pointed at colours that no longer exist (the resource check in CI caught it; a real build would have failed too).
* The two retired colours are defined again (marked as legacy), so leftover files can no longer break the build. Tested by recreating a repo with the leftovers present: all 10 checks pass.
* `setup-java` v4 -> v5 (the deprecation warning in the Actions log). The "Node.js 20" warning is only a notice from GitHub; the build still runs.
* The resource checker now explains that an unfamiliar file in its error list may be left over from an older version.

## Stale files (safe to delete from your repo; nothing needs them any more)
| File | Removed in |
|---|---|
| `app/src/main/res/drawable/pill_white.xml`, `pill_black.xml` | 0.10.0 |
| `app/src/main/java/com/opencheps/engine/BuiltinEngine.java` | 0.9.0 (replaced by Carballo) |
| `tools/EngineCheck.java` | 0.9.0 |
After deleting the two pill files you may also delete the two "legacy" colours at the end of `values/colors.xml`.

---

# 0.10.1 - getting the APK onto the phone reliably

Reported: extracting the downloaded `...arm64-v8a-debug.zip` fails with "invalid stored block lengths". That is a damaged zip (an interrupted / patchy download), not a problem in the app.
* Every CI build is now also published as a **GitHub Release**: the APK downloads directly (no zip to extract), with `SHA256SUMS.txt` to verify it.
* Workflow artifacts are stored without re-compressing the already-compressed APKs.

---

# 0.10.0 - new look ("graphite & brass"), and an answer to "the overlay vanishes when I turn data on"

## Design (complete redo; the layout ids and all behaviour are unchanged)
* **Palette**: warm graphite surfaces, ivory text, one antique-brass accent; sage / amber / terracotta for good / waiting / problem. Replaces navy + emerald. Every text / background pair passes WCAG AA (most AAA); checked numerically.
* **Main screen**: no boxed cards - quiet sections with small-caps brass labels separated by hairlines; serif title; segmented controls for colour and engine; thin brass slider; **Start / Stop are a fixed bottom bar** so they are always in reach. Copy rewritten in a calm, sentence-case tone (no emoji-style ticks, no "!").
* **Floating panel**: flat 16 dp card with a hairline brass outline; header with a small status dot, small-caps name and plain icon buttons (no filled circles); your move in serif as the focal point; evaluation as a quiet outlined figure (sage = good for you, terracotta = bad, amber = level); settings behind the gear; the minimised bubble shows the move in serif.
* **Arrow** is now azure (readable on cream, brown, green and grey boards, unlike the old green); the board frame follows the palette.
* **Launcher icon** recoloured (graphite + brass arrow) and its white corner pixels removed (they showed as little white corners on dark backgrounds); the round variant is a real circle.
* Previews (approximate renderings, not device screenshots): `docs/preview/`.

## "The overlay disappears when I turn on mobile data and enter the game"
Android ends background apps on phones with little RAM; turning on data wakes every syncing app (WhatsApp, Telegram ...) and the game then loads its online screens and ads. OpenCheps (and its overlay) goes with them, or a phone-manager / cleaner app force-closes it. Two additions:
* **The main screen now says why**: a line such as "Android closed OpenCheps to free memory (3 min ago)" (Android 11+; only for times it was running, not idle).
* **"Keep running" section**: one button for Android's "unrestricted battery use" setting (the normal fix for apps being closed in the background) and the advice to lock the app in the recent-apps list. New permission `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
If the overlay still goes: open OpenCheps, read that line and tap Share debug log (it now contains Android's exit reasons).

## Checks
All 10 desktop checks pass; resource references (including the new styles and ids) verified; `findViewById` types cross-checked per layout (41 calls); WCAG contrast table verified.

## Not verified here
The layouts were never rendered by Android (previews are my own renderings from the same colours and sizes); no device. The cause of the data-toggle problem is not proven - the new line and log are there to prove it.

---

# 0.9.1 - blinking panel, vanishing overlay, Stockfish switch

Reported: (1) the floating overlay blinks (disappears / reappears); (2) it sometimes disappears when mobile data is switched on or when a game starts; (3) picking Stockfish sometimes does not work or the overlay goes away.

## Causes found and fixed
| # | Cause | Fix |
|---|---|---|
| 1a | **Hide-for-capture blink.** While the board was not found yet (e.g. OpenCheps started before the chess app is on screen) the panel counted as "might be covering the board" and was hidden for ~180 ms on EVERY capture - a blink every half second. | An unknown board never counts as covered. The panel is only hidden for a capture when it really overlaps the known board (it normally never does). |
| 1b | **Card <-> bubble flip-flop.** The engine pills made the card taller than the room above the board on a tall phone (about 259 dp above the board vs a ~310 dp card); the dock code then collapsed and re-expanded. | The placement decision is now one pure function (`PanelPlacement`) that depends only on the geometry, so it cannot flip-flop; the default card is compact (about 165 dp: side + engine rows moved behind the gear button) so it fits. Tested on 4,637 screen / board / panel combinations: never over the board when a side has room, and placing twice always gives the same answer. |
| 1c | Arrows vanished for ~180 ms every 2.5 s (forced clean frame). | Every 8 s. |
| 2a | Android ended the screen capture (the cast chip, screen lock, another app casting ...) and the service silently removed everything. | The panel now stays and says "Screen capture was stopped by Android - open OpenCheps and tap Start again" (it closes itself after 5 min). |
| 2b | `OverlayService` is restarted by Android on its own after a process kill (default sticky): a lone, dead panel could come back - which looked like disappear / reappear. | `START_NOT_STICKY`. |
| 2c | Some phones drop overlay windows. | A watchdog (every 3 s) re-adds the panel / arrow window if the system removed it. |
| 2d | Memory: Stockfish hash 48 MB (its NNUE nets are large too) + Carballo 32 MB + the app, on a phone that is also running a chess app: Android kills the app and the overlay with it. | Stockfish hash 16 MB, Carballo 16 MB, `largeHeap`. |
| 3a | Stockfish was started on the sampling thread (freezes everything while it loads) and a failed start left a half-started Stockfish process running (RAM leak). | Started on the engine thread; a failed start kills its process. |
| 3b | A failed switch just flipped the pill back with no reason. | The status says why: "Stockfish is not in this APK (libstockfish.so missing)", or "Stockfish failed to start (... exited at start, code 132, illegal instruction: this CPU cannot run this build)". |

## Diagnostics (so the next report is precise)
* The debug log is now **written to a file**, so it survives the app being killed or crashing; crashes (with stack trace), low-memory events, "service destroyed because ...", projection stops and Stockfish failures are logged.
* **Share debug log** also adds Android's own record of why the app's process ended the last times (LOW_MEMORY / CRASH / USER_REQUESTED ... on Android 11+). That tells a crash from a memory kill from the system ending the capture.

## Checks
`bash tools/run_checks.sh` (10 checks, all pass): new `PanelPlacementCheck`; `StockfishProtocolCheck` now also covers a binary that dies at start; `CarballoCheck` no longer demands one specific winning move.

## Not verified here
No device: the Android classes are type-checked and the placement / engine logic is tested on a desktop, but the panel on a real screen, the system ending the capture, and a real low-memory kill could not be reproduced here.

---

# 0.9.0 - Carballo replaces the built-in engine (merged with your Carballo version)

Your zip was built on my 0.7.0, so it lacked the 0.8.0 fixes. Merged both: the 0.8.0 base (panel kept off the board, static-screen stall fix, detector fixes, new design, debug log) + your Carballo work.

## Engines
* **`BuiltinEngine` deleted.** Carballo (`CarballoEngine`, your adapter) is now the helper inside `HybridEngine`: instant first arrow (~150 ms) + safety net (Stockfish missing / crashed / illegal move).
* **Engine switcher kept**, ported to the new design: STOCKFISH / CARBALLO on the main screen (with a note saying whether `libstockfish.so` is really in the build) and as pills on the floating panel (live switch). A saved "builtin" setting from earlier versions now means Carballo. If Stockfish cannot start or restart, the session continues on Carballo and the pill follows.
* `HybridEngine` rewritten: always Carballo, optional Stockfish; abort during the quick phase skips the long search; no "No legal move" message after an on-purpose abort.
* `CarballoEngine`: now uses exactly the time asked for (it used to add 250 ms, which also stretched the "quick" phase to ~400 ms); hash size is a parameter (service uses 32 MB); minimum think 30 ms.
* One Carballo instance serves both roles (helper and chosen engine).

## From your version, kept
* Carballo sources + `CarballoEngine`, `LICENSE` third-party note (Carballo is GPLv3, as is Stockfish: the distributed APK is a combined work, so GPLv3 terms apply to it - keep source available).
* Softer start-position occupancy test in `PieceClassifier` (flat themes) and the "calibrate failed" numbers on the panel.
* Hiding the panel from the capture while calibrating - but only when it could be over the board (it normally parks off the board, so no flicker); settle time 180 ms.

## Tests (all pass: `bash tools/run_checks.sh`)
New `CarballoCheck`: tactics, mate-in-1/2 and the Stockfish-style mate score (99999 / 99998), score sign from the side to move, history with castling / en passant / promotion, 249 searches all legal, abort in 0.4 s, 8-0 vs a random mover. `HybridCheck` rewritten for the new class; `EngineCheck` removed with the engine; game/vision tests now play with Carballo.

## Not verified here
Android UI and service were type-checked for what I touched but not run; real Stockfish not run; Carballo's speed and memory (32 MB hash) on a phone not measured - on a desktop it passes all tests at 30-500 ms per move.

---

# 0.8.0 - "works sometimes / not again" fixed, panel off the board, new look

Reported: it works sometimes; after the first arrow it does not show a correct arrow again; the screenshot showed "Calibrate: can't find 32 pieces".

## Causes found (and fixed)
| # | Cause | Fix |
|---|---|---|
| 1 | **The floating panel sat ON the board** (old `placeBottomLeft` = screen height - panel height - 200, which on a tall phone is inside the board; the panel was also wider than the screen). The screen capture sees overlays, so pieces were hidden: calibration said "can't find 32 pieces" and the detector found NO board at all (reproduced with your screenshot). | New panel: fixed 276 dp width, always clamped to the screen, and `keepOffBoard()` moves it above or below the board whenever they overlap (and shrinks it to a bubble if there is no room). Dropping it on the board makes it jump off again. |
| 2 | **A static screen stalled the loop.** After a move the app waits for a SECOND identical frame to confirm it. Screen capture only delivers a frame when something on screen changes, so once the animation ends (no clock running, e.g. vs the computer) that second frame never comes: stuck on "Saw change..." and no arrow, ever. Same for "start the search" when the engine was still busy, and for the time-based "whose turn" guess. | `idleTick()`: when no new frame arrives the last frame IS the screen, so it is analysed again (confirm the change, start the search once the engine is free, make the turn guess). |
| 3 | Board detector wobbled / locked 2-4 px off at the real capture size (squares are only ~36 px there). | Periodic grid-line fit measured only in the square margins (piece edges repeat with the same period and fooled the old fit), aligned directly from the previous board, previous board kept unless it moved > 2 px. |
| 4 | (0.7.0) highlight misreads, king/queen on the other square colour. | see 0.7.0. |

Your real theme (drawn from your screenshot at the app's real capture size, 6-8 whole games, with and without highlight): detector exact, **487/487 frames followed**, 99.95 % of squares right.

## New look
* Floating panel: status dot (green / amber / red), the opponent's last move, YOUR best move in large type (SAN + squares), an evaluation pill, I-play toggle. The minimise button turns it into a small bubble that still shows the move.
* Main screen: navy + emerald, cards, segmented colour picker, tips card, honest think-time labels (no fake Elo numbers).
* "Something wrong?" card: **Share debug log** sends a short text log (board found, moves followed, un-followable screens with both positions, engine answers). No screenshots.

## Checks
`bash tools/run_checks.sh` runs everything below and CI runs it before each build:
resources (every @drawable/@color/@string/@id and R.* reference exists), rules, engine, game tracking, hybrid engine, Stockfish protocol (fake engine), vision, detector (120 layouts), **real-theme check on your screenshot** (`tools/sample/checkmate_start.png`).

## Not verified here
The Android UI and the service loop were not run (no device, no SDK): the new layouts / panel code are checked statically (references, types for the code I touched) but the first run on your phone is the real test. Real Stockfish was not run. If something misbehaves, use **Share debug log** right after.

---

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
