# GNSS Viewer

Shows the satellite data reported by an Android phone (Android 8+), and what is derived from it.

## Build
- **Android Studio:** open this folder, connect the phone with USB debugging on, press Run.
- **Without a computer setup:** put these files in a GitHub repository (keep the `.github` folder),
  open the Actions tab, run "Build APK", download the `GnssViewer-apk` artifact, unzip it on the
  phone and install the APK (Android will ask you to allow installing from that source).

## Use
Turn on location, allow **precise** location, and go outdoors. A first fix can take a minute.

## Notes
- The position is computed by the phone's GNSS chip. The app displays it; it does not recompute it.
- Pseudoranges are computed by the app from raw measurements and are not corrected.
- Raw measurements and navigation messages depend on the phone.
- Tap a satellite (sky plot or table) for public data: identity from the
  [IGS satellite metadata](https://igs.org/mgex/metadata/), orbit from [CelesTrak](https://celestrak.org/).
- The **Map** tab shows your position on [OpenStreetMap](https://www.openstreetmap.org/copyright).
- Those two files are downloaded at most once a day. Opening the map requests tiles around the area
  shown from OpenStreetMap's servers, which therefore learn your approximate position.
