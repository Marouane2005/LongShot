# LongShot

Scrolling (long) screenshots for Android 11 and newer.

## Build the APK (free, no Android Studio)
1. Create a new GitHub repository and upload the contents of this folder,
   including the hidden `.github` folder.
2. Open the Actions tab, then "Build APK", and wait for the run to finish.
3. Download the `LongShot-apk` artifact, unzip it, and install `app-debug.apk`.

With Git:

    git init && git add . && git commit -m "Add LongShot"
    git branch -M main
    git remote add origin <your repo URL>
    git push -u origin main

## Set up on the phone
1. Open LongShot and tap "Open Accessibility settings", then turn it on.
2. If Android 13 says the setting is restricted: Settings > Apps > LongShot >
   the three-dot menu > Allow restricted settings, then try again.

## Use
Tap LONG to start, STOP to finish. Drag the button up or down to move it.

## Limits
- Apps that block screenshots (banking, some video apps) cannot be captured.
- Moving content (video, animations) can stop the stitching early.
- Height is capped at about 16000 px.
