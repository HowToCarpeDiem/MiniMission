# MiniMission

Free Android app for planning and **flying automated missions with the DJI Mini 3** – waypoint routes
and area mapping (photo grids for orthophotos and 3D models). DJI Fly has no waypoint missions for
the Mini 3, so this app flies them itself through the DJI Mobile SDK V5 (Virtual Stick).

The goal of the project is to make mission planning and automated flights – including mapping
for orthophotos and 3D models – possible on **consumer drones**, not only on DJI's enterprise
models.

> ⚠️ **Experimental software – fly at your own risk.** The Mini 3 has no obstacle avoidance.
> Always keep the drone in sight, keep your hands on the remote and follow your local drone laws.
> Holding the **RTH button on the remote always interrupts a mission.**

**[⬇ Download the latest APK](../../releases/latest)**

| Area mapping route | 3D view |
|---|---|
| ![Area mapping route](docs/screenshots/planner.jpg) | ![3D view of a route](docs/screenshots/3d.jpg) |
| **Exact values for a point** | **Diagnostics screen** |
| ![Point editor](docs/screenshots/edit-point.jpg) | ![Diagnostics screen](docs/screenshots/main.jpg) |

Result of an area mission flown with the app – dense point cloud (after processing) and camera positions:

![Dense cloud and camera positions](docs/screenshots/dense-cloud.png)

## Features

- **Waypoint missions** – altitude (to 0.1 m), speed, camera pitch and drone heading per point;
  a white arrow on the map shows where the drone faces. Points can be stacked vertically
  (several altitudes over one spot).
- **Transit altitude** – the drone first climbs straight up to a safe altitude and only then
  flies to the first point.
- **Area mapping** – draw a polygon and get a lawnmower photo grid with front/side overlap,
  ground resolution (cm/px) estimate and an optional double (cross) grid for 3D models.
- **2D / 3D map** with 3D buildings, satellite imagery and the route drawn at its real altitude.
- **Live camera view** during the flight.
- **Export** – KML/KMZ (Google Earth) and Litchi CSV.
- **Flight log** – a GPX track of every flight.
- **Photo download** – copy photos from the drone's SD card to the phone, grouped by flight.
- **Safety** – preflight checks (GPS, batteries, home point, distance), DJI warnings,
  STOP / RTH / land buttons, the mission stops when the app leaves the screen.
- **DJI simulator** support for dry runs with the propellers removed.
- English and Polish – switch with the flag on the main screen.

**Altitudes are measured from the take-off point**, like in DJI Fly – not above the ground under
the drone. If you take off on a hill, the drone will be higher above a valley and lower above
rising ground.

## Requirements

- **Tested on DJI Mini 3 + RC-N1.** Mini 3 Pro and Mini 4 Pro are supported by the DJI SDK and
  may work, but are untested (the area-mapping overlap is calculated for the Mini 3 camera).
- An **RC-N1 / RC-N2** remote – the version without a screen, with the phone connected by cable.
  Remotes with a built-in screen (DJI RC, RC 2) are not supported.
- Android phone, 64-bit (arm64), Android 7.0 or newer.
- Internet on the first launch – the DJI SDK registers the app with DJI servers.

## Installation

1. Download `MiniMission-x.y.apk` from [Releases](../../releases/latest) and install it
   (allow installing apps from unknown sources).
2. Start the app with internet on, then connect the remote to the phone.
3. **Axis test (required once):** remove the propellers, tap *Start simulator* on the main screen,
   then *Axis test*. Missions are blocked until this test passes.
4. **Stop the simulator** (or restart the drone) before a real flight – the drone refuses to take
   off while the simulator is on.
5. Plan a route in *Route planner →*. Try it in the simulator first: long-press the map to start
   the simulator at that spot.

No DJI account or API key is needed to use the released APK.

## Building from source

1. Install Android Studio (JDK 17).
2. Create an app in the [DJI Developer Center](https://developer.dji.com/) (Mobile SDK) with the
   package name `com.dronemini3.minimission` – or change `applicationId` in `app/build.gradle.kts`
   and register that name instead.
3. Add your key to `local.properties` in the project root (this file must never be committed):
   ```properties
   DJI_AIRCRAFT_API_KEY=your-key
   # optional: second DJI app for com.dronemini3.minimission.debug,
   # so the debug and release builds can be installed side by side
   DJI_AIRCRAFT_API_KEY_DEBUG=your-debug-key
   ```
4. Build: `./gradlew assembleDebug` or `./gradlew assembleRelease`.
   Release builds are signed with the key from `keystore.properties`
   (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); without that file the debug key is used.

Unit tests (`./gradlew testDebugUnitTest`) cover the mission logic, which has no Android
dependencies (`app/src/main/java/.../mission`).

## License

[PolyForm Noncommercial 1.0.0](LICENSE.md) – free for any **non-commercial** use, modification
and sharing. **Commercial use requires the author's permission** – contact
[kamilburza03@gmail.com](mailto:kamilburza03@gmail.com).

Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors,
tiles by [OpenFreeMap](https://openfreemap.org); satellite imagery © Esri, Maxar, Earthstar Geographics.
This project is not affiliated with or endorsed by DJI.
