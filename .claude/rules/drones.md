---
paths:
  - "app/src/main/java/com/flockyou/detection/remoteid/**"
  - "app/src/main/java/com/flockyou/data/repository/DroneFlight.kt"
  - "app/src/main/java/com/flockyou/service/RemoteId*.kt"
  - "app/src/main/java/com/flockyou/scanner/remoteid/**"
  - "app/src/main/java/com/flockyou/ui/components/RemoteId*.kt"
  - "app/src/main/java/com/flockyou/ui/components/*Drone*.kt"
  - "app/src/main/java/com/flockyou/ui/screens/drones/**"
  - "app/src/main/java/com/flockyou/ui/screens/MapLiveDroneLayer.kt"
---

# Drone Remote ID

- **Remote ID rows have four methods**: a drone's row can carry `DRONE_REMOTE_ID`, `DRONE_INTERCEPT`, `DRONE_CIRCLING` or `DRONE_FOLLOWING`. Recognise one with `DroneFlightPattern.isRemoteIdMethod(method)`, never `== DRONE_REMOTE_ID`; the DAO queries list all four names, so a new flight pattern must be added there too. The row's method and level are never lowered; the current state is in the snapshot.
- **Drone flight patterns** (`detection/remoteid/DroneFlightPatternAnalyzer.kt`, thresholds in `DetectionConstants.RemoteIdFlight`) are judged on the drone's track relative to the phone and are never guessed without a phone fix. Live drone data reaches the UI through the detection row (`RemoteIdSnapshot` in `rawData`: `track`, `flightStatus`, `flightPattern`, `flightDetail`); the phone's own positions are never written there. The live map layer is `ui/components/RemoteIdLiveMapLayer.kt` with its screen wiring in `ui/screens/MapLiveDroneLayer.kt`.
- **Recorded drone flights**: `detection/remoteid/DroneFlightRecorder.kt` (pure, unit tested) collects each drone's positions from the tracker's one-per-second track into flights (a 5 minute gap starts a new one, 45 minutes for a drone with a broadcast ID that was lost in the air: `FLIGHT_RESUME_MS`; at most 2,000 points, thinned beyond); `service/RemoteIdFlightRecording.kt` writes a flight every 15 s and once after its last position. Nothing is recorded in ephemeral mode, and the phone's position is never part of a flight. `DroneFlightReplay.kt` interpolates the position for the replay. A flight row that was deleted (history cleared from the UI process) is not written back (`DroneFlightRepository.save(record, firstWrite)`), and `clear(now)` / `forget(id, now)` set a cutoff so the tracker's 10 minute window cannot bring wiped or ephemeral positions back. Flights are keyed by UAS ID once the drone has one (a changed row address does not split a flight). One vertical kind per flight: height, or altitude when no height was sent (`verticalIsAltitude`), never mixed.
