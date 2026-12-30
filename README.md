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
- The app has no internet permission, so nothing leaves the phone.
