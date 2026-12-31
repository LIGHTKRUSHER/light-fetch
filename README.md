# LIGHT Fetch

Universal all-in-one Android video & music downloader. Paste or share a link, pick the quality, and save the media straight to your device.

## Features & Functions

- Paste any link (or share it from Chrome or another app): smart link parsing handles shared text with titles, tracking/redirect wrappers, short links, and links with `&amp;` entities.
- Multi-step link resolver: yt-dlp extractor first, then a static page parser (og:video, `<video>`, `.m3u8`/`.mp4` in page source), then a hidden WebView sniffer for JS-rendered players, with the page passed as `Referer` to the downloader.
- Clear, localized error messages for unsupported sites, login/verification walls, removed content, blocked requests, region locks, DRM-protected content, network timeouts, and unavailable formats.
- Built-in patched yt-dlp engine (Eporner player-hash fix included) with an in-app "Update yt-dlp" button so the extractor stays current when sites change.
- Download video as MP4 in Best, 1080p, 720p, or 480p quality.
- Extract audio as MP3 in 320, 192, or 128 kbps quality.
- Live download progress with percentage, download speed, ETA, and clear status while converting audio to MP3 or merging video, plus a Cancel button.
- Foreground service keeps downloads running in the background with progress, finished, and failed notifications (original app icon as large icon).
- Local download history (last 30 items) with Open, Share, and Remove actions, saved to `Download/LIGHT Fetch`.
- Circular adaptive app icon, dark neon-purple UI, and full localization in 9 languages (English, Indonesian, Vietnamese, Filipino, Simplified Chinese, Traditional Chinese, Portuguese (Brazil), Japanese, Malay).

## Supported Devices

- General compatibility with Android 8.0 (API 26) and newer, including low-to-mid RAM devices.
- Works on ARM64, ARMv7, x86, and x86_64 devices via the universal APK.
- Requires an internet connection for fetching info and downloading media.

## Limitations / Known Issues

- Requires the app to stay alive while downloading; aggressive battery optimization may stop long downloads in the background.
- Some sites change frequently or enforce login/DRM/region restrictions; use "Update yt-dlp", open the media link directly, or wait for an engine update if a link fails.
- The WebView media sniffer cannot capture `blob:` streams; sites that require a logged-in or age-verified session may still need cookies.
- Only single media items are supported (playlists are ignored).
- Saving files requires storage permission on Android 10 and below.
- Download only content that you own or have permission to save; respect each platform's terms of service and copyright.

## Official Links

- Telegram Community (discussion, support & bug reports): https://t.me/lightkrushercommunity
- MagiskModule Author Page: https://www.magiskmodule.com/author/lightkrusher
- GitHub: https://github.com/LIGHTKRUSHER
