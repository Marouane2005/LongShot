# LongShot

LongShot takes scrolling (long) screenshots on Android. Tap a floating button, and the app scrolls the current screen for you, captures it piece by piece and joins the pieces into one tall PNG.

## Features
- Floating LONG / STOP button that can be dragged anywhere on the screen.
- Scrolls the page automatically and stops when the end is reached.
- Seamless stitching: the status bar, app bar and bottom navigation appear once, and the floating button never ends up in the image.
- Saves the result as a single PNG in `Pictures/LongShot`, so it shows up in your gallery.
- Everything stays on your phone. The app has no internet access and sends nothing anywhere.

## Requirements
- Android 11 (API 30) or newer.

## Install
1. Download `LongShot.apk` from the [latest release](../../releases/latest) and open it on your phone. Allow installs from your browser or file manager if Android asks.
2. Open LongShot and tap **Open Accessibility settings**, then enable the LongShot service.
3. If Android says the setting is restricted: Settings > Apps > LongShot > three-dot menu > **Allow restricted settings**, then try again.

## Use
Open the page you want to capture and tap **LONG** to start. Tap **STOP** to finish early. Drag the button to move it.

## Permissions
LongShot is an accessibility service. It uses two accessibility capabilities, and nothing else:
- **Take screenshots**, to read the screen content.
- **Perform gestures**, to scroll the page.

It does not read the text on your screen and requests no other permissions.

## Limits
- Apps that block screenshots (banking, some video apps) cannot be captured.
- Moving content (video, animations) can stop the stitching early.
- The output height is capped at about 16000 px.

## Build
No Android Studio is needed. Push the repository to GitHub and the **Build APK** workflow runs the unit tests and builds a debug APK, available as the `LongShot-apk` artifact on the workflow run.

To build locally you need JDK 17, the Android SDK (API 34) and Gradle 8.7:

    gradle testDebugUnitTest assembleDebug

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
