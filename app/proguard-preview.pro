# Extra R8 rules for the non-debuggable "preview" build only.
#
# The debug build is debuggable, and AGP turns R8's optimiser off for
# debuggable builds; that configuration is the one validated on devices
# (launch, 20/20 extensions, Asura's zstd path - see proguard-rules.pro).
# Preview is not debuggable, so without this line it would be the first build
# ever to run R8's optimiser (inlining, class merging, argument removal) over
# code that extension APKs call reflectively and by name.
#
# Keep it off until an optimised preview has passed the same device checks
# with real Tachiyomi/Mihon and Aniyomi extensions. Removing this line is the
# whole change, and it should be its own release.
-dontoptimize
