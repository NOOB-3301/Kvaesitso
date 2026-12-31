# Porting Quark to Blood

`app/` is all logic and drawing (Blood, testable on a computer). `shell/` is the Android side: vendored Blood host (MIT, `shell/android/LICENSE-blood`), a small C bridge and thin Java classes. The Kotlin app in the parent folder is the reference until the port is done.

    blood check && blood test app && ./build.sh     # build/quark.apk, installs beside the old app

A box is ticked only after comparing with the old app on a device.

## How it fits together
- `app/core.blood` has the shared state and services. Read it first. Each feature is one Blood file (more files named `<feature>_*.blood` are fine) and one Java class in `shell/java/dev/arka/quark/`.
- Codes between the two: the hundreds digit names the feature, see `core.blood`.
- The scaffold draws the pages and calls `<feature>_results` on the search page, then every `<feature>_overlay`. Back asks every `<feature>_back` first.
- Texts are the old app's string names through `q.t`, icons are its drawables through `q.icon`, settings are its `settings.json` names through `q.prefs`. New texts go into `shell/assets/strings-extra/en`, one `name=text` per line.
- Work in a worktree with your own `APP_ID=dev.arka.quark.<name>`, and wrap every `adb` use in `scripts/with-device`.

## 0. Risks
- [x] Blood surface over the wallpaper (translucent `BloodView`)
- [x] Third-party widget inside a scrolling page. The root view must report no transparent region, or moved widgets are cut off. It trails the page by up to about one frame.
- [x] Wallpaper blur. Must be blur *behind*: a background blur also smears Blood's surface.
- [x] Typing with the system keyboard, launching apps
- [ ] The same on a real phone, with start time, frame times and memory against the old app (emulator timings vary too much to use)

## 1. Home screen
- [ ] App grid and list layout, columns, icon size, labels, work and private profiles, live updates on install/remove
- [ ] Icons: adaptive, legacy to adaptive, shapes, themed, forced themed, icon packs (appfilter, grayscale map), dynamic clock and calendar, custom icon or text
- [ ] Badges: notifications, suspended, cloud files, shortcuts, profile, plugins, hidden
- [ ] App shortcuts, pinned shortcuts (CONFIRM_PIN_SHORTCUT), item popup, details, uninstall, share
- [ ] Search bar: styles, colors, bottom, fixed, keyboard on open, launch on enter
- [ ] Gestures: swipe up/down/left/right, double tap, long press, home button. Actions: search, widgets, notifications, quick settings, screen lock, power menu, recents, feed, launch item, launcher settings, none
- [ ] Favorites: pinned, frequently used, ordering, tags, dock
- [ ] Wallpaper dim and blur, system bar colors and hiding, orientation, charging animation
- [ ] Assistant activity

## 2. Search
- [ ] Ranking and weights, transliteration, filters and filter bar, hidden results, reversed results
- [ ] Apps, shortcuts, contacts (with WhatsApp), calendar, tasks.org
- [ ] Files: Quark's index, Nextcloud, Owncloud
- [ ] Calculator, unit converter, currencies
- [ ] Wikipedia, websites, places (OpenStreetMap with map tiles and opening hours)
- [ ] Music (iTunes, Deezer, opens Spotify), Spotify sign-in
- [ ] Android settings
- [ ] Quick actions: call, message, email, contact, alarm, timer, event, open URL, web search, app search, share, custom intent, private space lock
- [ ] Plugins: files, contacts, calendar, places, weather

## 3. Widgets
- [ ] Clock: digital 1 and 2, orbit, analog, binary, segment, empty, custom. Parts: date, alarm, battery, music, favorites, Smartspacer
- [x] Weather: Open-Meteo
- [ ] Weather: MET Norway, OpenWeatherMap, Bright Sky, Breezy Weather, plugins
- [ ] Music, calendar, notes (Markdown, linked files), favorites, third-party with resize and configure
- [ ] Widget picker, several widget pages, feed

## 4. Settings and the rest
- [ ] All settings screens
- [ ] Color, shape, transparency and typography schemes, import and export
- [ ] Tags, hidden items, custom names
- [ ] App lock, crash reporter, log, debug export, licenses, easter egg
- [x] Restore, reading old Quark backups
- [ ] Backup
- [ ] Translations
- [ ] TalkBack

## 5. Size and speed
- [ ] Under 5 MB, start time, 120 Hz scrolling and memory measured against the old app
