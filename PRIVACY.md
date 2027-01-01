# Privacy Policy

**Wishlist Counter** · Effective January 1, 2027

Wishlist Counter is an open-source Android app published by p-lorenzo. It is an unofficial tool, not affiliated with, endorsed, or sponsored by Valve Corporation.

## Summary

The developer of this app does not receive, collect, sell, or share any of your data. There is no developer-operated server, account, advertising, analytics, or crash reporting. The app talks directly to Steam from your device.

## Data stored on your device

- Your Steamworks Financial API key, encrypted with a key held by Android Keystore.
- The games you add, with their AppIDs and optional wishlist baselines.
- Wishlist, sales, and revenue reports downloaded from Steam for those games.
- Public Steam data for those games: store details, prices, player counts, achievement statistics, and recent review text. Reviewer names and Steam IDs are not stored.
- Your preferences, notification rules, and widget settings.

This data stays in the app's private storage on your device, wherever you keep it. Android cloud backup and device transfer are disabled for the app.

## Data sent from your device

All requests use HTTPS and go to Valve or its content delivery network:

- `partner.steam-api.com` receives your Financial API key, the AppIDs you monitor, and the requested dates, in order to return your reports.
- `api.steampowered.com`, `store.steampowered.com`, and Steam image servers receive the AppIDs or image addresses needed to show public data. Your key is never sent to them.

As with any internet request, these servers can see your IP address. Valve handles this data under the [Steam Privacy Policy](https://store.steampowered.com/privacy_agreement/).

If you export a CSV file, it is saved to the location you choose. Links you open are handled by your browser.

## Permissions

- **Internet and network state**: download reports from Steam.
- **Notifications**: optional alerts you configure.
- **Background work** (wake lock, run at startup, foreground service): scheduled synchronization, which you can turn off in Settings.

## Retention and deletion

Data is kept until you remove it. Use **Settings → Delete all local data**, remove a single game or your key, or uninstall the app. Exported files are yours to delete. You can revoke your API key at any time in Steamworks.

## Children

The app is intended for professional game developers, not for children.

## Changes and contact

Changes are published in this file, with full history in the repository. For questions, open an issue at <https://github.com/p-lorenzo/steam-wishlist-counter/issues>. Never include your API key or financial data in an issue.
