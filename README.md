# ReelQueue for Android

Feature creators' Reels on your shoutout page, with their permission:

- **Profiles:** Mark a creator's whole profile, or just a single reel or post they approved. Profiles are pulled in and ranked by likes and comments.
- **Captions:** Write any number of templates, used one by one or at random. The creator is always credited as `@handle`.
- **Daily autopost:** At your chosen time, the app downloads the next reel with yt-dlp (via youtubedl-android, the same engine Seal uses) and posts it through Instagram's official API. It runs in the background even when the app is closed.

## Install

Download `ReelQueue.apk` from the latest **Release** of this repo and open it on your phone. Allow "install unknown apps" if Android asks. If your phone is old or unusual and the app won't install, use `ReelQueue-universal.apk` instead.

New builds install over the old one and keep your data.

## One-time setup

1. **Instagram:** Make your shoutout page a Professional (Creator or Business) account and link it to a Facebook Page.
2. **Meta app:** Create one at developers.facebook.com and add the Instagram product (*API setup with Facebook login*).
3. **Token:** In the Graph API Explorer, generate a token with `instagram_basic`, `instagram_content_publish`, `pages_show_list`, `pages_read_engagement` and `business_management`. Extend it to a long-lived token in the Access Token Debugger.
4. **Connect:** In the app's Settings, paste the token, tap **Test connection**, then tap your page.
5. **Downloads:** Under Settings → Downloading, log in with a **spare** Instagram account, not your shoutout page.
6. **Autopost:** Turn on *Post automatically once a day* and pick a time.

The token lasts about 60 days. When posts fail with an auth error, generate a new one and paste it in.

## Notes

- Android may delay background work for apps it considers unused. If posts run late, open Settings → Apps → ReelQueue → Battery and choose **Unrestricted**.
- If downloads start failing, tap **Update download engine** in Settings.
- The signing key in `app/` is only for this personal app, so every build installs over the last one. Keep this repo private.
