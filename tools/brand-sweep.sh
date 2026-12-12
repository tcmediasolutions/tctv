#!/bin/sh
# tcTV: every visible "OwnTV" in the core's string resources (all languages) becomes "tcTV".
# Left alone: lines naming a URL, GitHub, the licence or the upstream author, and style/theme
# names (only strings*.xml and donottranslate.xml are touched).
CORE="$1"
RES="$CORE/core/src/main/res"
for f in "$RES"/values*/strings*.xml "$RES"/values*/donottranslate.xml; do
  [ -f "$f" ] || continue
  sed -i '/https\?:\|[Gg]it[Hh]ub\|ahXN00\|GPL\|[Ll]icen[sc]e/!s/OwnTV/tcTV/g' "$f"
  sed -i 's/\bAn tcTV\b/A tcTV/g; s/\ban tcTV\b/a tcTV/g' "$f"   # "an OwnTV" reads wrong once the name starts with a consonant sound
done
# One phrase across tcTV and tcLauncher: the recently watched row reads "Continue watching" (English).
sed -i 's|<string name="home_row_keep_watching">Keep watching</string>|<string name="home_row_keep_watching">Continue watching</string>|' "$RES/values/strings_features.xml" 2>/dev/null
echo "brand sweep: $(grep -rl 'tcTV' "$RES" | wc -l) files now say tcTV, $(grep -rho 'OwnTV' "$RES"/values*/strings*.xml | wc -l) OwnTV left (URL/licence lines)"
