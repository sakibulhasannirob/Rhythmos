#!/usr/bin/env python3
"""Static invariants for the v2.8.6 postmortem fixes.

Usage: python3 checks/check_invariants.py [repo-root]
Exits 1 listing every violated invariant. These are source checks, not a
substitute for the JVM unit tests in app/src/test (run in CI).
"""
import pathlib, re, sys
root = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else ".")
src = root / "app/src/main/java/com/taikoris/rhythmos"
def read(name):
    p = src / name
    return p.read_text() if p.exists() else ""
fails = []
def check(name, ok):
    print(("PASS " if ok else "FAIL ") + name)
    if not ok: fails.append(name)

catalog = read("MusicCatalog.kt"); player = read("PlayerScreens.kt")
lyrics = read("LyricsRepository.kt"); vm = read("MusicViewModel.kt")
login = read("YouTubeLogin.kt"); catalog_screens = read("CatalogScreens.kt")
jio = read("JioSaavnFallback.kt"); continuity = read("AudioContinuity.kt")
core = read("CoreLogic.kt")

# H1: bounded() must shut its executor down
check("H1 bounded executor shutdown", "shutdownNow()" in catalog)
# H2: no process-global resolve/ladder deadline fields
check("H2 no global resolveDeadlineMs field", not re.search(r"@Volatile private var resolveDeadlineMs", catalog))
check("H2 ThreadLocal resolve context", "ThreadLocal<ResolveContext" in catalog)
check("H2 single-flight per track", "inFlight" in catalog and "putIfAbsent" in catalog)
# H3: deadline-aware probe + JioSaavn, reduced load retry, watchdog guard
check("H3 probe timeout capped by remaining budget", "probeTimeoutMs" in catalog)
check("H3 JioSaavn internal deadline", "deadlineMs" in jio)
check("H3 load retry policy <= 2", "DefaultLoadErrorHandlingPolicy(5)" not in continuity)
check("H3 watchdog checks in-flight resolve", "isResolving" in continuity)
# H4: pagination termination
check("H4 seen-cursor set + page cap", "seenSearchCursors" in vm and "MAX_SEARCH_PAGES" in core)
check("H4 no-new-items stop", "nextSearchCursor" in vm)
# H5: logout tombstone + callback barrier
check("H5 signed-out tombstone", "KEY_SIGNED_OUT" in login and "harvestAllowed" in login)
check("H5 removeAllCookies has callback", "removeAllCookies(null)" not in login)
# U1/U2: light canvas, nothing over artwork, no blur in frame
check("U1 canvas constants light", "CANVAS_EMBERS = 12" in core and "CANVAS_RIBBON_BUNDLES = 2" in core
      and "CANVAS_FRAME_MS = 67" in core)
check("U1 no 64 embers / 5 ribbons", "repeat(64)" not in player and "for (ribbon in 0..4)" not in player)
check("U2 no canvas overlay inside artwork frame", player.count("CanvasVisual(") <= 2)  # definition + background call
check("U2 no blur layer in artwork", ".blur(" not in catalog_screens)
# U3: no timestamp stretching, offset keyed by source
check("U3 no lyrics timestamp stretch", "val ratio" not in lyrics)
check("U3 offset keyed by source+track", "lyricsOffsetKey" in core and "lyricsOffsetKey(source, trackId)" in vm)
print(f"\n{len(fails)} invariant(s) violated" if fails else "\nAll invariants hold")
sys.exit(1 if fails else 0)
