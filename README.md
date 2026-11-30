# ReelQueue for Android

Log in once. Then, in the Instagram app, open any reel → tap **Share** → **ReelQueue**. ReelQueue fetches the reel with Seal's engine (yt-dlp) and posts it to your account with your hashtags, crediting the creator.

## Install

Download `ReelQueue.apk` from the latest **Release** of this repo and open it on your phone. If it won't install, use `ReelQueue-universal.apk` instead.

## First-time setup (once)

Instagram only allows posting through an official Meta app, so you create one once:

1. **Account type:** In Instagram, switch your account to a Professional (Creator or Business) account.
2. **Create the app:** On a computer, go to developers.facebook.com/apps → Create app → Other → Business.
3. **Add Instagram:** Add the product **Instagram** → **API setup with Instagram business login**.
4. **Redirect URL:** In Business login settings, add this OAuth redirect URI: `https://localhost/reelqueue/`
5. **Tester invite:** Go to App roles → Roles → Add people → Instagram Tester, and enter your username. Then in Instagram, go to Settings → Website permissions → Apps and websites → Tester invites → Accept.
6. **Connect:** Copy the **Instagram app ID** and **Instagram app secret** into ReelQueue, then tap **Log in with Instagram**.

That's it. ReelQueue refreshes your login automatically, so you don't need to do this again.

## Using it

- **Mark a reel:** In Instagram, tap Share → ReelQueue (or paste a link in the app).
- **Hashtags tab:** Your hashtags and caption options. The creator's @ is always included.
- **Settings:** Choose to post once a day at a set time, or right after you mark a reel.

If posts run late, open Android Settings → Apps → ReelQueue → Battery → **Unrestricted**.
