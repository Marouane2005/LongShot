# LongShot

[![CI](https://github.com/Marouane2005/LongShot/actions/workflows/build.yml/badge.svg)](https://github.com/Marouane2005/LongShot/actions/workflows/build.yml)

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
2. Open LongShot and tap **Open Accessibility settings**, then enable the LongShot service. The app shows whether the service is on and marks the first step as done.
3. If Android says the setting is restricted: tap **Open App info** in LongShot (or go to Settings > Apps > LongShot), open the three-dot menu, choose **Allow restricted settings**, then try again.

### F-Droid
LongShot is being submitted to F-Droid. F-Droid signs its builds with its own key, which is different from the key on the GitHub APK. Android won't update one over the other, so if you switch between the GitHub APK and the F-Droid build, uninstall the app first.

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
- The output height is capped at 20000 px. On very wide screens the image is scaled down so it stays within a fixed memory budget.
- A swipe that Android cancels is retried, but pages that never scroll are treated as finished.

## Build
Requirements: JDK 17 and the Android SDK (platform 37). Gradle is provided by the wrapper.

    ./gradlew testDebugUnitTest lintDebug assembleDebug

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Run a single test class with `./gradlew testDebugUnitTest --tests com.marouane.longshot.StitcherTest`.

GitHub Actions runs the same command on every push and pull request and uploads the debug APK as the `LongShot-apk` artifact.

## Project structure
- `Stitcher.java`: joins overlapping frames into one image. Plain Java, so it is unit tested on the JVM with synthetic pages.
- `CaptureService.java`: the accessibility service, floating button, scrolling loop and PNG saving.
- `MainActivity.java`: the onboarding screen. It reads whether the service is enabled and shows what to do next.
- `app/src/main/res`: Material 3 theme, colour and spacing tokens, fonts, vector icon.

## Third-party
The interface uses IBM Plex Sans and IBM Plex Mono, licensed under the SIL Open Font License 1.1 (`licenses/IBM-Plex-OFL.txt`).

## Contributing
Issues and pull requests are welcome. Run the build command above before sending a change, and add a test for any change to `Stitcher`.

## License
MIT. See [LICENSE](LICENSE).
