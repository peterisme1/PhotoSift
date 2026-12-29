# PhotoSift — private Android photo review (v0.1)
Native Java Android project for Android 11 and newer. No server, analytics, cloud account,
network permission or external runtime libraries. The project targets Android 14 and
uses the Android 35 build SDK. It is a source project, not an APK.

## What it does
* Reads images indexed by Android MediaStore, including accessible external storage.
* Exact duplicates: compares SHA-256 file hashes among files with the same byte size.
* Similar photos: DCT perceptual image hash (63 AC bits), Hamming radius 8, color and aspect
  constraints. A BK-tree searches quality-ranked group representatives, avoiding chained
  matches between unrelated images. Exact-only groups are not repeated in Similar.
* Quality score (0–100): thumbnail Laplacian variance, exposure, contrast and resolution.
  Possible blur, extreme exposure, and under-0.4-megapixel images are marked separately.
* Screenshots: folder/filename heuristic; large images: at least 10 MiB.
* Photo review list with thumbnails, size, dimensions, quality score, and full-image preview.
  Compare group opens a horizontal side-by-side view for the first 20 images.
* Only the explicit "Select exact-copy extras" action proposes a batch; all other selection
  is manual. No files are modified by a scan.
* Review → Trash opens Android's own permission confirmation. No permanent-delete API is used.
  An all-selected exact or similar group is blocked. The last approved batch can be sent to
  Android for restoration. The phone's own trash may have an expiration date and space may
  not be reclaimed until emptied. Keep an independent verified backup.

## Build on Windows (Android Studio)
1. Extract this ZIP to a normal folder such as C:/Projects/PhotoSift.
2. Install Android Studio and let its setup install Android SDK Platform 35 and SDK tools.
3. Open the extracted PhotoSift folder (the one containing settings.gradle). The project
   uses Android Gradle Plugin 8.7.3, Gradle 8.9, and JDK 17 (Android Studio's bundled JDK
   may work). No Gradle wrapper is bundled. If Android Studio asks for a Gradle distribution,
   use Gradle 8.9; install it locally and select its installation directory in
   Settings > Build, Execution, Deployment > Build Tools > Gradle, or generate a wrapper
   as shown below. Allow the first sync to download build dependencies.
4. Build > Build Bundle(s) / APK(s) > Build APK(s) (menu wording may vary by version).
   The debug APK is normally at app/build/outputs/apk/debug/app-debug.apk.
5. Transfer only the APK you built to your phone. Open it from Files, allow installation
   from that specific trusted source if Android asks, install, then turn that install
   permission off again. Alternatively, connect the phone by USB, enable developer options
   and USB debugging, select your device in Android Studio and click Run. Disable USB
   debugging after testing.

### Command line (alternative)
With Gradle 8.9, JDK 17 and Android SDK Platform 35 installed, set ANDROID_HOME and PATH as
needed. From the extracted directory:
    gradle wrapper --gradle-version 8.9
    .\gradlew.bat :app:assembleDebug
The wrapper generation needs the installed Gradle to start. If using GitHub instead, this
ZIP includes .github/workflows/build.yml: put the project contents at the root of your own
private repository, including the hidden .github folder, and run the workflow. It produces
a debug APK artifact. Do not upload any photos to the repository.

## Use on your phone
1. Open PhotoSift, tap Scan photos, and choose access to all photos if you want a complete
   local scan. Android 14+ can grant only selected photos; the app then scans that subset.
   To change partial access, use the app's Photos permission settings and rescan.
2. Keep the app open while scanning. Exact duplicates are hash-verified; similar/quality
   candidates are only suggestions. Scan time varies with library size and storage.
3. Review Exact, Similar, Screenshots, Quality, Large, and All. Tap an image to enlarge it.
   Select only pictures you no longer need; inspect similar groups before selecting.
4. Verify the external backup again. Tap Review → Trash and approve in Android's dialog.
   Keep one image per group. Start with small test batches.
5. Restore last batch uses Android's untrash confirmation. It only remembers the most recent
   approved batch; older batches may be in the phone's gallery trash. Restore before expiration.
   A successful Android dialog reports request approval, not a guarantee that every file moved.
   Rescan afterward and check the gallery trash. Never empty trash until independently verified.
   A trash move may not immediately free disk space.

## Important limitations
This is a computer-vision prototype, not a trained neural AI model. No CLIP, face identity,
expression ranking, semantic photo recognition, document OCR, video processing, cloud-only
photos, or private app directories. The blur metric may mislabel intentional bokeh or low-detail
scenes; a high score doesn't mean a photo has more personal value. Perceptual hashing misses
some crops, rotations, edits, and burst frames, and can group unrelated content. Screenshots
with unusual filenames may be missed. Supported image decoding varies by Android device.
Resolution uses indexed metadata. On large libraries, scanning can take time and use battery;
the app scans anew each time and does not persist photo descriptors. Android permissions,
OEM trash handling and the actual APK have not been tested in the provided build environment.

## Validation
The independent vision engine has a synthetic Java test:
    javac -d test-out app/src/main/java/com/peter/photosift/Vision.java tests/VisionTest.java
    java -cp test-out com.peter.photosift.VisionTest
It checks hash robustness, near-match filters, exposure/blur scoring, and BK-tree Hamming
search against brute force. This test passed in the development workspace. The complete
Android application still needs compilation and a device smoke test.

Suggested device smoke test: copy five expendable photos to a test folder (two identical,
one edited copy, one blurry image, and a screenshot). Confirm exact detection, score and preview,
select one extra, approve trash, restore it, and confirm the original bytes before scaling up.
