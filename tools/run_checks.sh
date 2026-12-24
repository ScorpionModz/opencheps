#!/usr/bin/env bash
# Runs every desktop check (no Android SDK needed; needs a JDK and python3).  From the repo root:
#   bash tools/run_checks.sh
set -u
cd "$(dirname "$0")/.."
E=app/src/main/java/com/opencheps/engine
V=app/src/main/java/com/opencheps/vision
OUT=$(mktemp -d)
fail=0
run() {   # name, command...
  local name=$1; shift
  local log="$OUT/$name.log"
  if "$@" >"$log" 2>&1 && tail -n 1 "$log" | grep -q "ALL OK"; then
    echo "PASS  $name"
  else
    echo "FAIL  $name"; tail -n 25 "$log"; fail=1
  fi
}
J="java -Djava.awt.headless=true"

run resources            python3 tools/check_resources.py

SP="-sourcepath tools/stubs:app/src/main/java"
javac -d $OUT/place app/src/main/java/com/opencheps/overlay/PanelPlacement.java tools/PanelPlacementCheck.java && run panel-placement java -cp $OUT/place PanelPlacementCheck
javac -d $OUT/rules   $V/ChessRules.java tools/ChessRulesCheck.java                                    && run rules      java -cp $OUT/rules ChessRulesCheck
javac -nowarn -d $OUT/carballo $SP tools/CarballoCheck.java 2>/dev/null                               && run carballo   java -cp $OUT/carballo CarballoCheck
javac -nowarn -d $OUT/sim      $SP tools/GameSimCheck.java 2>/dev/null                                && run gamesim    java -cp $OUT/sim GameSimCheck 7 12 0.2
javac -nowarn -d $OUT/resync   $SP tools/ResyncCheck.java 2>/dev/null                                 && run resync     java -cp $OUT/resync ResyncCheck
javac -nowarn -d $OUT/deepen   $SP tools/DeepenCheck.java 2>/dev/null                                 && run deepen     java -cp $OUT/deepen DeepenCheck
javac -nowarn -d $OUT/pace     $SP tools/PaceCheck.java 2>/dev/null                                   && run pace       java -cp $OUT/pace PaceCheck
javac -nowarn -d $OUT/hybrid   $SP tools/HybridCheck.java 2>/dev/null                                 && run hybrid     java -cp $OUT/hybrid HybridCheck
javac -nowarn -d $OUT/sf       $SP tools/StockfishProtocolCheck.java 2>/dev/null                      && run stockfish-protocol java -cp $OUT/sf StockfishProtocolCheck
javac -nowarn -d $OUT/vis      $SP tools/VisionCheck.java tools/DetectorCheck.java tools/VisionGameCheck.java tools/RealTheme.java tools/RealThemeCheck.java tools/ResumeCheck.java tools/MidGameCheck.java 2>/dev/null \
  && { run vision     $J -cp $OUT/vis VisionCheck
       run detector   $J -cp $OUT/vis DetectorCheck
       run real-theme $J -cp $OUT/vis RealThemeCheck tools/sample/checkmate_start.png 4
       run resume     $J -cp $OUT/vis ResumeCheck tools/sample/checkmate_start.png
       run midgame    $J -cp $OUT/vis MidGameCheck tools/sample/checkmate_start.png; }
echo
[ $fail = 0 ] && echo "ALL CHECKS PASSED" || echo "SOME CHECKS FAILED"
exit $fail
