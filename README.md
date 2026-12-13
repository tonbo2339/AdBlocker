# AdBlocker

**English** | [日本語](README.ja.md)

An ad blocker for Android. It uses a VPN that runs only on the device to block DNS lookups for ad and tracker domains. No root is required, and the contents of your traffic are never sent anywhere.

> **The code, documentation and icon in this repository were made by [Claude Code](https://claude.com/claude-code) (Anthropic's AI coding tool).**

<p>
  <img src="docs/screenshots/en/home-dark.png" width="240" alt="Home (protected, dark mode)">
  <img src="docs/screenshots/en/stats.png" width="240" alt="Statistics">
  <img src="docs/screenshots/en/log.png" width="240" alt="Query log">
</p>

**Contents:** [Download](#download) · [Getting started](#getting-started) · [Features](#features) · [Limitations](#limitations) · [Troubleshooting](#troubleshooting) · [Privacy](#privacy) · [Blocklists](#blocklists) · [Building](#building) · [Project layout](#project-layout) · [License](#license)

## Download

Download `AdBlocker-vX.Y.apk` from [Releases](https://github.com/tonbo2339/AdBlocker/releases/latest) and install it (you need to allow installing apps from unknown sources).
Once installed, the app checks for new versions and updates itself.

- Requires Android 8.0 or later

### Getting started

1. Open the app (on Android 13 and later, it asks for the notification permission the first time)
2. Turn on the "Ad Blocking" switch on the Home tab, and allow the VPN connection request that Android shows
3. When the status shows "Protected", ad blocking is running. You can open Settings from the button at the top right

## Features

### Blocking

- **Ad blocking**: Blocks connections to the hundreds of thousands of domains listed in StevenBlack hosts, AdGuard DNS filter and HaGeZi Pro.
- **CNAME cloaking detection**: Also blocks trackers disguised as a site's own subdomain, when the CNAME target is on the blocklist.
- **Block Apps' Own DNS** (optional): Also filters lookups sent straight to public DNS servers such as 8.8.8.8 or 1.1.1.1. Encrypted DNS (DNS over HTTPS / TLS) to these servers is refused, so apps fall back to the phone's DNS.
- **Private DNS warning**: Tells you when "Private DNS" is set to a hostname, which stops blocking from working.

### Your own rules

- **Choose blocklists**: Turn the built-in lists on or off, or add your own by https URL or from a file on the phone (read again with the daily update).
- **Block & Allow Domains**: Block or allow domains yourself. A rule also covers subdomains, and allow rules win. You can use the wildcard `*` (such as `ads.*` or `*tracker*`) and IP addresses or ranges (such as `203.0.113.0/24`; for blocking only). An IP address blocks any name that resolves to it.
- **Rules as text**: Import or export your rules as a plain text file (one rule per line, `@@` for allow; hosts files can be read too; up to 5,000 rules per import).
- **Excluded Apps**: Chosen apps bypass ad blocking and connect as usual (for apps that break with ad blocking).
- **Wi-Fi Without Blocking**: Ads are not blocked on Wi-Fi networks you choose by name, such as a home network that already blocks ads. A network without a password does not turn blocking off, even if it has the same name as one you have joined with a password (protection against fake Wi-Fi, Android 12 and later). Switches automatically, even while the app is closed. Reading the Wi-Fi name requires location access ("Allow all the time" to switch while the app is closed) and the phone's Location turned on, but your location itself is never used.

### Turning it on and off

- **Pause**: Stops blocking for 5 minutes, 15 minutes or 1 hour without turning the VPN off. While paused, the notification shows when blocking resumes and has a Resume button.
- **Home screen widget**: Tap it to turn blocking on or off, or use its pause / resume button. It can be resized down to just the shield and the status.
- **Quick Settings tile**: Turn blocking on or off from the notification shade (tap it while paused to resume).
- **Launcher shortcuts**: Long-press the app icon for "Pause / Resume" and "On / Off".
- **Control from Other Apps** (optional, off by default): Apps such as Tasker or MacroDroid can turn blocking on or off or pause it with a broadcast. See [Control from other apps](#control-from-other-apps).
- Resumes automatically after a reboot or an app update, and works with Always-on VPN.

### DNS

- **Fast lookups**: Answers are cached for their TTL. When a DNS server is slow, other servers are asked in parallel, and a failure is reported right away instead of making apps wait for a timeout. Large answers that switch to TCP are handled too.
- **Encrypted DNS** (optional): Sends lookups to Cloudflare, Google, Quad9 or a server of your own (server name or URL, plus its IP address) over DNS over TLS (port 853) or DNS over HTTPS (port 443, for networks that block 853). If the method you choose can't connect, the other one is tried with the same provider, and if neither connects, your network's DNS is used.

### Log and statistics

- **Query log**: Shows the last 500 lookups, whether each was blocked, how long it took, and which app made it (Android 10+). Search by domain or app name, and tap a lookup to block or allow it. By default the log is kept only in memory, but you can also keep 1, 7 or 30 days on the phone and export it as CSV (the app asks before deleting a saved log when you turn the log off or shorten the period). The log itself can be turned off.
- **Why is it blocked?**: Tap a row in the log or in "Top Blocked Domains" on the Statistics tab (or use "Check a Domain" in Block & Allow Domains) to see which list or rule it matches.
- **Statistics**: Shows today's counts, a 7-day chart, all-time totals, the most-blocked domains and apps, and how many blocks each list covers. Response times (average, slowest, share answered from the cache, number of lookups with no answer) are shown too. Statistics save only counts, not which sites you visited (the most-blocked domains and apps and the per-list counts are kept only in memory).

### Updates, backup and appearance

- **Automatic blocklist updates**: Fetches the latest lists once a day (you can choose the time).
- **Automatic app updates**: Checks GitHub Releases once a day and installs new versions automatically (you can choose to only be notified).
- **Update on Wi-Fi Only**: Automatic updates of blocklists and the app don't run on mobile data (on by default).
- **Notification settings**: App updates, blocklist updates, blocking stopped and the running indicator can each be turned on or off.
- **Settings backup**: Exports your blocked and allowed domains, excluded apps, Wi-Fi networks without blocking, blocklists (including ones added by URL) and other settings to a file, which you can import on a new phone. Wi-Fi names are part of these settings, so they are also in the file and in Android's own cloud backup of the app's settings. Blocklists added from files on the phone, the "Control from Other Apps" switch, statistics and logs are not included.
- Light mode / dark mode (follows the device setting)
- English / Japanese (follows the device language; on Android 13 and later you can set a language per app)

### Control from other apps

Off by default. While it is on, any app on the phone can send these broadcasts to the package `io.github.tonbo2339.adblocker`, so leave it off unless you use it.

| Action | Effect |
|---|---|
| `io.github.tonbo2339.adblocker.action.START` | Turn blocking on |
| `io.github.tonbo2339.adblocker.action.STOP` | Turn blocking off |
| `io.github.tonbo2339.adblocker.action.PAUSE` | Pause (extra `minutes`, default 15, at most 1440) |
| `io.github.tonbo2339.adblocker.action.RESUME` | Resume |

Android may refuse START from the background. In that case a notification asks you to open the app.

## Limitations

- Android allows only one VPN at a time. Starting another VPN app turns AdBlocker off.
- Blocking doesn't work while "Private DNS" is set to a hostname (set it to "Automatic" or "Off"). The app shows a warning when this happens.
- Blocking works on domain names, so it can't change page layouts. The blank space where an ad was, a broken-image icon (×) or a "close" button may remain. To remove those as well, also use an ad blocker that runs inside the browser (such as Firefox with uBlock Origin).
- Ads served from the same domain as the content (such as YouTube video ads), connections to hard-coded IP addresses, and apps' own DNS over HTTPS to servers other than the major public DNS can't be blocked.
- Some sites show their own ads (such as store affiliate banners) when other ads are blocked. These come from the same servers as the site or the store, so blocking them would break the site or the store itself.
- Some sites hide the whole page when they detect ad blocking ("please allow ads"). The service most often used for this (html-load.com / content-loader.com) is never blocked, so the page stays readable, but some ads may appear.

## Troubleshooting

- **Ads aren't blocked**: If Home shows a "Private DNS" warning, set Private DNS to "Automatic" or "Off" in the phone's settings. If only a certain app or browser gets through, turn on "Block Apps' Own DNS" in "Settings → DNS", or turn off secure DNS in the browser.
- **A site or app stopped working**: Tap the blocked domain on the Log tab and choose "Allow". To leave a whole app out, choose it in "Settings → Excluded Apps". If HaGeZi Pro++ is on, turning it off may fix it.
- **Blocking stops on its own**: Using another VPN app turns AdBlocker off. To have blocking restart automatically even if the app is closed, turn on "Always-on VPN" on the phone from "Settings → Set Up Always-on VPN".
- **Company sites or the router's settings page don't open**: While Encrypted DNS is on, addresses that only work inside that network may not be reachable. Turn Encrypted DNS off in "Settings → DNS".
- **Getting a log to look into a problem**: Tap "Version" 5 times in "Settings → Updates" to show "Developer" in Settings, where you can record and export a debug log (domain names and Wi-Fi names are not recorded).

## Privacy

- The VPN runs only on the device and carries only DNS lookups. The contents of your traffic are not read and are not sent anywhere.
- The app connects to the outside for three things: forwarding allowed DNS lookups (to your network's DNS; to public DNS when that can't answer; to the provider you chose while Encrypted DNS is on), downloading blocklists (from each list's source), and checking for and downloading app updates (GitHub).
- The log and statistics are never sent off the device. By default the query log is kept only in memory. It is saved to a file on the phone only when you choose 1, 7 or 30 days under "Keep Log".
- The location permission is used only to read the Wi-Fi name for "Wi-Fi Without Blocking".

## Blocklists

| Source | License |
|---|---|
| [StevenBlack/hosts](https://github.com/StevenBlack/hosts) | MIT |
| [AdGuard DNS filter](https://github.com/AdguardTeam/AdGuardSDNSFilter) | GPL-3.0 |
| [HaGeZi Pro](https://github.com/hagezi/dns-blocklists) | GPL-3.0 |
| [HaGeZi Pro++](https://github.com/hagezi/dns-blocklists) (off by default) | GPL-3.0 |

- Lists can be turned on or off in "Settings → Blocklists". You can also add a list in hosts, domain, `*.domain` or Adblock format by its https URL, or from a file on the phone. From Adblock-format lists only the domain rules are used; rules that hide parts of a page (such as `example.com##.ad`) are ignored.
- Lists are fetched once a day (or with "Update Now" in the app). Nothing is downloaded if the ETag hasn't changed.
- Each source is stored separately, and if a source can't be fetched, its previous copy continues to be used. A built-in list with fewer than 1,000 rules is treated as broken and isn't used.
- Allow rules (`@@||domain^`) are supported.
- Until the first download finishes, the StevenBlack hosts list bundled with the app (`app/src/main/assets/blocklist.txt`) is used (only while StevenBlack hosts is turned on).

To update the bundled list:

```
curl -sSL https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts \
  | tr -d '\r' | awk '$1=="0.0.0.0" && $2!="0.0.0.0" {print tolower($2)}' | sort -u \
  > app/src/main/assets/blocklist.txt
```

## Building

Open this folder in Android Studio and run it. From the command line:

```
gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
gradlew testDebugUnitTest      # unit tests
gradlew lintDebug
```

`assembleRelease` needs a signing config (point `signing.properties` in `local.properties` to the config file) and fails without one. To build an unsigned APK just for checking, add `-Padblocker.allowUnsigned=true`.

### Releases and automatic updates

The app checks `https://api.github.com/repos/tonbo2339/AdBlocker/releases/latest`, and if the tag (such as `v0.9.0`) is newer than the app's version (`versionName`), it downloads and installs the attached `.apk`.

1. Increase `versionCode` and set `versionName` to the new version in `app/build.gradle.kts`
2. Build, and attach the APK to a release tagged `v<versionName>`

Before installing, the app checks that the package name is the same, that the version is higher, and that the signature matches the installed app.
On Android 12 and later, updates after the first one install without asking (only the first one shows a confirmation).

## Project layout

Source files are in `app/src/main/java/io/github/tonbo2339/adblocker/`, split into folders (packages) by role. The paths below are relative to this folder.

**DNS and blocking**

| File | Contents |
|---|---|
| `vpn/AdBlockVpnService.kt` / `vpn/TunLoop.kt` / `vpn/QueryHandler.kt` | The VPN itself / reading lookups from the tun / handling one lookup (deciding what to block, cache, forwarding, recording statistics and the log) |
| `vpn/DnsForwarder.kt` / `vpn/VpnConstants.kt` | Forwarding to upstream DNS (encrypted DNS, then plain DNS, then TCP) / VPN constants |
| `dns/Packets.kt` / `dns/Dns.kt` / `dns/DnsCache.kt` | Parsing and building IPv4 / IPv6 packets and DNS messages / caching answers |
| `block/Filter.kt` / `block/UserRules.kt` / `vpn/Pause.kt` | Filtering each lookup (pause, Wi-Fi without blocking, your blocked / allowed domains, blocklist) |
| `block/BlockList.kt` / `block/DomainSet.kt` / `block/RuleParser.kt` / `block/RuleText.kt` | Loading and matching the blocklist (parent domains and allow rules) / parsing one line in hosts / domain / Adblock format / rules as text |
| `block/DomainCheck.kt` | Finding out why a domain is (or isn't) blocked |
| `dns/UpstreamDns.kt` / `dns/TcpDns.kt` | Choosing upstream DNS servers (the network's DNS first, public DNS as backup) / retrying over TCP |
| `dns/EncryptedDnsClient.kt` / `dns/EncryptedDnsResolver.kt` / `dns/Doh.kt` / `dns/CustomDns.kt` | Encrypted DNS (DNS over TLS / HTTPS, failover between them, your own server) |
| `vpn/PrivateDnsMonitor.kt` | Detecting "Private DNS" set to a hostname |

**Blocklists and updates**

| File | Contents |
|---|---|
| `block/BlockListUpdater.kt` | Downloading blocklists (URLs and files) |
| `update/UpdateJobs.kt` / `update/UpdateJobService.kt` / `update/UpdateSchedule.kt` | The daily automatic updates (blocklists and the app) and "update now", run with JobScheduler: time, network conditions and retries |
| `update/AppUpdater.kt` / `update/InstallResultReceiver.kt` | Automatic updates from GitHub Releases |

**Log and statistics**

| File | Contents |
|---|---|
| `log/QueryLog.kt` / `log/QueryLogFiles.kt` / `vpn/QueryOwners.kt` / `data/StatsStore.kt` | Query log (in memory) / saving it to files / finding which app made a lookup / daily counts |
| `block/ListBreakdown.kt` / `ui/DomainActions.kt` | Blocks per list / the block / allow menu and the reason for a domain |

**Screens**

| File | Contents |
|---|---|
| `ui/MainActivity.kt` / `ui/LogAdapter.kt` | Home / Statistics / Log tabs |
| `settings/SettingsActivity.kt` / `settings/SettingsBuilder.kt` | Settings top page / shared parts of the settings screens |
| `settings/DnsSettingsActivity.kt` / `settings/LogSettingsActivity.kt` / `settings/UpdateSettingsActivity.kt` / `settings/NotificationSettingsActivity.kt` / `settings/BackupSettingsActivity.kt` | The DNS / Log / Updates / Notifications / Backup settings pages |
| `ui/RulesActivity.kt` / `settings/BlocklistsActivity.kt` / `ui/AppListActivity.kt` / `settings/WifiSettingsActivity.kt` | Block & Allow Domains / Blocklists / Excluded Apps / Wi-Fi without blocking |
| `data/SettingsBackup.kt` / `settings/SettingsFiles.kt` | Exporting and importing settings / names of exported files |
| `ui/CardLayout.kt` / `ui/BarChartView.kt` / `ui/InputDialog.kt` / `ui/Insets.kt` | Rounded cards / the 7-day chart / one-line input dialog / padding for the screen edges |

**Turning it on and off**

| File | Contents |
|---|---|
| `vpn/BlockingControl.kt` | On / off and pause, shared by everything below |
| `surface/ShortcutActivity.kt` / `vpn/RemoteControlReceiver.kt` / `vpn/ResumeReceiver.kt` | Launcher shortcuts and widget / broadcasts from other apps / the Resume button in the notification |
| `surface/AdBlockTileService.kt` / `surface/AdBlockWidget.kt` / `surface/StatusSurfaces.kt` | Quick Settings tile / home screen widget / updating both |
| `vpn/WifiNetworks.kt` / `vpn/BootReceiver.kt` | Watching the connected Wi-Fi name / resuming after a reboot or an app update |

**Other**

| File | Contents |
|---|---|
| `AdBlockerApp.kt` | Setup when the app starts |
| `Proc.kt` / `ipc/` / `surface/UiIntents.kt` | The screens run in their own process (`:ui`), so their memory does not stay in the always-running VPN process: which process is running / how the screens talk to the VPN process (`Core` → `CoreProvider` → `CoreHandlers`) / opening the screens from notifications and the tile |
| `surface/Notifications.kt` / `data/Prefs.kt` | Notifications / saved settings |
| `log/DebugLog.kt` / `log/Diagnostics.kt` / `dns/DnsDebugStats.kt` / `settings/DeveloperSettingsActivity.kt` | Debug log for troubleshooting / the app state written at its start / its DNS counts and failures / developer settings (tap the version 5 times in "Settings → Updates"). Domain names and Wi-Fi names are not recorded |

## License

[MIT License](LICENSE). Each blocklist follows its own license (see [NOTICE](NOTICE)).
