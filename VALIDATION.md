# Validation report

## Parser smoke test

Command:

```bash
./tools/run_parser_smoke_test.sh '/path/to/chrome-snapshot'
```

Validated against the supplied 11 MB Chrome/Blink MHTML snapshot. Result:

```text
title=Free & unlimited Avatar/World ripping! | RipperStore Forums
charset=UTF-8
root=https://forum.ripper.store/topic/112080/free-unlimited-avatar-world-ripping/6
parts=40
aliases=69
containsChinese=true
containsMojibake=false
```

The test explicitly checks that the decoded root HTML contains `你好！看起来您对这段对话很感兴趣` and does not contain the characteristic `ä½` / `ï¼` mojibake fragments.

## Source-level safety checks

- `AndroidManifest.xml` intentionally has no `android.permission.INTERNET`.
- WebView `allowFileAccess=false` and `allowContentAccess=false`.
- JavaScript is disabled by default.
- Resources not contained in the archive are returned as offline/404 for HTTP(S).
- Main-frame `file://`, `content://`, `intent://`, and custom-scheme navigation is blocked.
- Only explicit user action can hand an HTTP(S) link to an external browser.
- MHTML reads are bounded to 256 MiB. Standalone HTML uses a 32 KiB probe and streams the body to WebView.

## Large standalone HTML

The debug APK built with Gradle 9.5.0 and Android SDK 37.1. The JVM tests in
`HtmlDocumentTest` check the 32 KiB probe, reopening and reading through the end
of a simulated 300 MiB HTML stream, charset detection at a split UTF-8 character,
and the separate MHTML size limit. A local file check with a 32 MiB JVM heap also
read all 314,572,872 bytes of a generated HTML file and verified its final Chinese
text with both known and unknown file sizes.

These checks cover the reader's input stream. Rendering depends on WebView and
device memory. The Android smoke script checks visible text after a 16 MiB HTML
comment. That device check has not been run locally.

## R8 release validation

CI runs the existing debug JVM unit tests, builds debug and optimized release, requires the R8 mapping, verifies the APK signature, and compares actual file sizes against pre-60. AGP does not expose testReleaseUnitTest for this optimized release variant. Device-level smoke/regression tests remain recommended; JVM tests alone do not prove optimized APK runtime compatibility.
