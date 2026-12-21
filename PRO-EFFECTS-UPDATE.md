# FX rack Pro effects update

The 17 Pro effects in the standard FX rack are:

1. Chorus / Doubler
2. Flanger
3. Phaser
4. Tremolo
5. Bitcrusher
6. Robot Voice
7. Metallic Bell
8. Slow Tremor
9. Lo-fi Tape
10. Vinyl Crackle
11. Low-pass Sweep
12. Band-pass Sweep
13. Slow Tide
14. Super High Voice
15. Baby Voice
16. Behind You
17. Spring Reverb

Each is marked with the Pro crown in both the effect chip and its selected effect panel. Existing free effects remain unchanged.

Pro effects follow the app's existing premium manifest policy: free users can audition and edit them, and the project records the exact Pro effect while it remains enabled. The existing server-verified Pro export check then applies. Turning the effect off removes its dependency from the manifest; archives preserve the effect entitlement record with its track.

Added a unit test asserting that exactly 17 rack effects are Pro and that the manifest entry is removed when a Pro effect is disabled.

Build verification was attempted with `./gradlew :app:compileDebugKotlin --offline`, but the wrapper distribution is not cached and network access to services.gradle.org was unavailable. Android compilation remains unverified.
