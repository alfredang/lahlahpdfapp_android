# LahLah PDF (Android)

![Platform](https://img.shields.io/badge/platform-Android%208%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)

Read, mark up, combine and sign PDFs on an Android phone or tablet. No account and no ads; documents
and signatures stay on the device, and the app does not ask for the internet permission.

This is the Android version of [LahLah PDF](https://github.com/alfredang/lahlahpdf) for iPhone, iPad, Mac
and Windows. All versions save standard PDF annotations, so a file marked up on one stays editable on the others.

<img src="screenshot.png" alt="LahLah PDF on Android: a signature placed on a sample agreement" width="270">

**Status:** version 1.0.1 was sent to Google Play review on 24 December 2026.

## Features

- **Sign**: draw a signature once, place it on any page, drag to move, resize
- **Mark up**: highlight, underline, strike through, text, notes, freehand drawing, boxes; undo and redo
- **Pages**: move, rotate, delete, insert a blank page or another PDF; combine several PDFs into one
- **Read**: find text, open password-protected PDFs, print, share
- **Flattened copy**: share a copy with every mark burned into the page

## How it works

| Part | Where |
|---|---|
| PDF engine (open, save, flatten, merge) with PDFBox-Android | `app/src/main/java/com/tertiaryinfotech/lahlahpdf/pdf/` |
| Page rendering with `PdfRenderer`, editing and undo | `.../editor/` |
| Library and signatures, stored in app-private files | `.../data/` |
| Compose screens | `.../ui/` |

Opening a PDF splits it into the pages without editable annotations and a list of annotations. The list is
drawn over the page while editing and written back as PDF annotations on save.

## Build and test

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest              # model tests
./gradlew :app:connectedDebugAndroidTest      # PDF engine and signing flow, needs an emulator or device
./gradlew :app:bundleRelease                  # signed bundle; needs keystore.properties (never committed)
```

Publishing: `scripts/play_release.py --track production --dry-run`, then without `--dry-run`. The store text is
in `store/listing.json` and the release notes come from the top entry of `CHANGELOG.md`.

Developed by [Tertiary Infotech Academy Pte Ltd](https://www.tertiaryinfotech.com).
[Privacy](https://www.tertiaryinfotech.com/privacy) · [Terms](https://www.tertiaryinfotech.com/terms)
