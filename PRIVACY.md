# PHOENIXA Privacy Policy

_Last updated: 28 December 2026_

PHOENIXA ("the app") is a client for Jellyfin media servers on phones, tablets, Android TV, Google TV and Fire TV. It is developed by Hanson as an independent project. This policy explains what the app does with your information.

## Summary

**PHOENIXA does not collect, sell or share any personal data with its developer.** It has no ads, no analytics, no tracking and no servers run by the developer. What it stores stays on your device and on the Jellyfin server you use. A few features connect to other services so they can work. They are all listed below.

## What the app stores on your device

- The address of the Jellyfin server you enter, your username, and the sign-in token the server issues (your password is **not** stored)
- Your app settings, such as language, theme, playback options, and preferred audio and subtitle languages
- Where you stopped in films and episodes, until your server has it
- A cache of posters and artwork, so pages load faster
- On phones and tablets: the films and episodes you choose to download. Other apps can't open them
- The links of the IPTV (M3U) playlists you add, and their channel lists. Some links contain a username or password from your provider
- After a crash: a short technical report. It stays on the device and is never sent anywhere

The app removes old cached files by itself. Uninstalling the app, or clearing its data, removes everything above.

## Who the app talks to

- **Your Jellyfin server.** The app sends your sign-in details, your requests to browse and play, your watch progress and favourites, and the device's name and app version. The server is run by you or by whoever invited you, and its own privacy practices apply. The developer of PHOENIXA has no access to it. When a phone is used as the TV's remote, its button presses, what you type for the TV and which text box is open there also pass through this server.
- **Services your server uses.** Some servers play videos directly from a storage service (for example TorBox), or show pictures from a film database (for example TMDB). Your device then connects to that service, which can see your IP address, as with any website.
- **IPTV playlists and channels.** If you use Live TV, the device connects to the addresses in the playlist and to the channels' servers. They can see your IP address. PHOENIXA comes with no playlists and no channels. A playlist you send from your phone to your TV goes through your own Jellyfin server.
- **Notifications (phones and tablets, if your server has them turned on).** The app gets a notification ID from Google's Firebase Cloud Messaging and sends it to your server with the device's name and app version. Google delivers the notifications under [Google's privacy policy](https://policies.google.com/privacy).
- **Voice search.** Your device's own speech service (for example Google's or Amazon's) turns your speech into text. PHOENIXA receives only the text and does not record or store your voice.

## Region for seasonal themes

To show the right festivals, the app works out your country from the mobile network, or from the time zone when there is none. For India it also works out whether to show Kerala's festivals, from the mobile network and the languages you use. It does not use GPS and does not ask for your location. On a phone in India, the region found is saved with your account on your own Jellyfin server, so your TV can use it too. You can choose another region, or turn seasonal themes off, under **Settings → Seasonal themes**.

## Permissions

- **Internet and network state:** to reach your server and the services above
- **Notifications:** to tell you about new titles, messages from your server's owner, and downloads. The app works without it
- **Background work:** so downloads continue while the screen is off
- **TV home screen:** on Android TV and Google TV, to show your unfinished titles in "Continue watching"

## Data deletion

- **Sign out**, or remove your profile under **Who's watching? → Manage profiles**. This removes your sign-in from the device and your notification ID from the server.
- **Turn off notifications** in Settings to remove only the notification ID.
- **Delete downloads** under **Settings → Downloads**, and **playlists** under **Settings → IPTV M3U**.
- **Uninstall the app**, or clear its data, to remove everything from the device.

Your Jellyfin account and its watch history belong to your server. Ask that server's owner to delete them.

## Children

The app is not directed at children and does not knowingly collect information from anyone.

## Changes

If this policy changes, the updated version will be published at this same address with a new date.

## Contact

Questions about this policy? Email **hanson.in@outlook.com** or open an issue at https://github.com/hansonds/PHOENIXA/issues
