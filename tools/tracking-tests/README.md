Unit tests for the tracking core (`com.gtltagger.tracking`): combat/fight state machine, sessions, persistent queue,
upload worker with back-off/recovery, consent gating, JSON, tier references.
They run without Minecraft (`sh tools/tracking-tests/run.sh`). They do NOT cover `client/tracking/TrackingGlue.java`,
which needs the Minecraft jars and is only compiled by Gradle / GitHub Actions.
