# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow the app's `versionName`.

Versions were renumbered on 2026-11-02 to grow more slowly: 1.0 to 1.5 became 1.0.0 to 1.0.5, and 2.0 to 2.1.3 became
1.1.0 to 1.1.4. The APKs of those versions still show their old number in Settings; from 1.1.5 on, the number shown
matches.

## [1.2.2] — 2026-12-04

### Changed
- The "Undo" message after deleting stays a few seconds (4) instead of 10; Android keeps it longer when the
  accessibility settings ask for more time.

## [1.2.1] — 2026-11-30

### Added
- **Undo after deleting**: moving photos or videos to the trash shows a message with an "Undo" button that puts
  them back, from the grid and from the viewer.
- **Motion Photos** (Pixel and phones using the same format): a badge on their thumbnails, and a button in the
  viewer to play their video. It's read straight from the file, also in the locked folder.
- **"On this day" home screen widget**: a photo taken on this day in previous years, opening it in the app.
- **GIF queue**: several GIFs can be started; they're created one after the other, and a waiting one can be
  cancelled from its notification.

### Fixed
- Swiping to the next photo right after saving an edit no longer sends you back to the edited photo.

### Changed
- Updated dependencies (Compose, Android Gradle plugin, Gradle); the app now builds against API 37.1.
- Code cleanup: lint finds no errors or warnings, and it now runs on every push.

## [1.2.0] — 2026-11-28

### Added
- **Encrypted locked folder**: hidden photos and videos are now encrypted (AES-256-GCM), with their name, date and
  original folder. Their keys are protected by the Android Keystore and only work after your fingerprint or screen
  lock. Items hidden by earlier versions are encrypted the first time the locked folder is opened. Removing the
  screen lock erases the key: the folder then says which items can't be opened anymore. The locked folder is no
  longer copied to a new phone: unhide items before changing phones.
- **Tablets, foldables and landscape**: a navigation rail on the side, more columns as the window widens, the
  viewer's actions kept together, and the editors' tools next to the photo or video.
- **Swipe** left and right between Photos, Albums and Collections.
- **Collections as a list**, with "On this day" as a wide card on top.
- **GIFs in the background**: a GIF being created can continue in the background, with its progress in a
  notification that opens the GIF when it's done.
- **Clearer error messages**, saying what went wrong in plain words, with a button to copy the technical details for
  a bug report.

### Fixed
- **Locked folder**: leaving the locked folder while unhiding photos could leave them in both places, and unhiding
  them again made duplicates. Leaving the screen while hiding photos could also leave them in both places.
- **"Set as"** now always offers the wallpaper, even without an app like Google Photos.
- Emptying the trash, and other changes Android can refuse, no longer close the app when they fail.
- A long GIF creation could fail at the very end ("ENOENT") if Android cleared the app's cache meanwhile.
- Starting a selection by long-pressing no longer moves the grid under the finger when "On this day" is shown.

## [1.1.6] — 2026-11-05

### Added
- **Pinned albums**: long-press an album (or use its menu) to pin it to the top of Albums, in the order pinned.
- **Albums hidden from Photos**: a folder (WhatsApp, screenshots…) can be left out of the Photos tab, "On this day"
  and the Photos and Videos collections. It stays in Albums, marked with an icon.
- **Rename an album** and **delete an album** (its items go to the trash), from the album's menu.
- **Edit the date taken** of a photo or video, from the viewer or for a selection: shift them all by the same amount,
  or set them all to one date. The date is written into the file (EXIF with its timezone for photos, the movie header
  for MP4, MOV and 3GP videos), so other apps show the same date.
- **Remove the location** from the original file of JPEG, PNG and WebP photos, from the viewer or for a selection.

### Fixed
- **Screenshot editing**: editing a screenshot from the system's screenshot preview and saving it closed the app; it
  now goes back to where you were.
- Files opened from another app now show their new name or date after being renamed or edited.

## [1.1.5] — 2026-11-02

### Changed
- The version number in Settings now follows the new numbering (1.1.4 showed "2.1.3"). Nothing else changes from
  1.1.4.

## [1.1.4] — 2026-11-02

### Added
- **Back to the top**: tapping Photos or Albums in the navigation bar while already on that tab scrolls back to the
  top and expands the title.

### Fixed
- **Locked folder**: if the index couldn't be written after a file was copied into the locked folder, the copy was
  left behind while the original stayed in the gallery, so the item showed in both places. The copy is now removed
  and the original kept.
- **GIF editor**: mirroring twice left the Save button enabled, as if something had changed.

### Changed
- The code was reorganized into smaller files, documented throughout, with named constants instead of raw numbers.
  No change in how the app works, apart from small visual details: the photo editor's mirror button is highlighted
  while mirrored, empty screens center their text, and the selection bar spaces its buttons evenly.

## [1.1.3] — 2026-11-02

### Fixed
- **Smoother with large libraries**: sorting, filtering and grouping into albums now run in the background instead
  of on the main thread, so scrolling no longer stutters after a refresh.
- **Outdated lists**: when several refreshes overlapped, a slower, older one could finish last and overwrite the newer
  result, briefly bringing back a photo you had just deleted. Only the latest refresh is kept now, and one that
  started before a change (delete, favorite, edit) is restarted.
- **Locked folder**: a load still running when the app relocked could put the hidden items back in memory. It's now
  cancelled on relock.
- **Locked folder index**: the previous version of the index is kept as a backup, so if the index is ever damaged the
  hidden items keep their original folder and date. Writing the index now fails loudly instead of silently keeping
  the old one.

### Changed
- The locked folder's explanations (in the app and the README) now say that files are hidden, not encrypted.

## [1.1.2] — 2026-11-02

The 1.1.1 release was published with the version number of 1.1.0 inside the app, so it wasn't seen as an update.
1.1.2 contains the same changes with the right version number.

### Fixed
- **Video restarting after a screenshot**: taking a screenshot (or any new photo arriving) while watching a video
  made it restart from the beginning, even when paused. The viewer now follows the item being shown rather than its
  position in the list, and a paused video stays paused where it was.
- **Location when sharing**: if a photo's clean copy couldn't be made, the original was shared instead, with its
  location. Such photos are now left out of the share, with a message.
- **Locked folder**: if its index file were ever damaged, the hidden files could no longer be seen. Files missing
  from the index are now listed anyway, and the index is rebuilt on the next change.

### Added
- Unit tests for the main features (80 tests), run on the computer with Robolectric, on every push.

## [1.1.0] — 2026-11-02

### Added
- **Collections tab**, next to Photos and Albums: On this day, Favorites, all Photos, all Videos, Trash and the Locked folder, so Albums
  only lists your folders. It can also be the tab the app opens on.
- **Favorites**: a heart in the viewer and in the selection bar, a heart on favorite thumbnails, and a Favorites
  collection. It uses Android's own favorite flag, so other gallery apps see the same favorites.
- **Locked folder**: hide photos and videos from the gallery and from every other app. It opens with your
  fingerprint, face or screen lock, locks again as soon as you leave the app, and its screens can't be captured
  (screenshots, recent apps). Items are moved to the app's private storage, excluded from cloud backups, and can be
  put back in their original folder. They are deleted if the app is uninstalled, which the app explains up front.
- **On this day**: photos taken on today's date in previous years, in Collections and as one card per year at the
  top of Photos (that row can be turned off in Settings).
- **Fast scroller**: while scrolling, a handle appears on the right; drag it to jump through the grid, with a
  month and year bubble.
- **Slideshow** from the viewer's ⋮ menu, with an adjustable time per photo (2 to 10 s). A tap stops it.
- **Copy** to another folder, **rename**, and **create an album** (name it, then pick the photos to move or copy).
- **Set as** wallpaper, contact picture… through the apps that support it.
- **More details in Info**: camera, lens, aperture, shutter speed, ISO, focal length, frame rate and bitrate for
  videos, and the location with an "Open in Maps" button (handled by your maps app; Gallery stays offline).
- **Remove location when sharing** (Settings → Privacy, off by default): shared photos are sent as copies without
  GPS data. Formats that can't be edited in place (HEIC…) are sent as JPEG. Videos are shared as they are.
- **Photo editor**: new Adjust (light, contrast, color, warmth), Draw (6 colors, adjustable size, undo) and
  Hide tabs. Hide pixelates what you paint over, in blocks too coarse to recover faces, plates or text.
- **Video editor**: speed (0.25× to 4×, keeping the pitch of the sound), remove the sound, and save the current
  frame as a photo (with the same rotation and crop).
- The app version is shown at the bottom of Settings.

### Changed
- **New icon**: two mountains and an orange sun, in a minimalist line style, with a dark version.
  Settings → App icon: Automatic (follows the system theme, on launchers that support it), Light or Dark.
- The selection bar now has Favorite, Move, Share, Delete and a ⋮ menu (Select all, Copy to, Locked folder).

### Fixed
- "Edit with Gallery" from the share menu crashed on Android 11 and 12.

## [1.0.5] — 2026-11-02

### Added
- **Swipe to close**: in the viewer, swipe a photo or video up or down to go back. It follows the finger, shrinks
  and the background fades; release it early and it springs back. Zoomed-in pictures and pinches don't trigger it.
- **Animated back gesture**: during Android's back swipe, the current screen shrinks and follows the finger,
  then closes on release or comes back if the swipe is cancelled.

### Fixed
- **Dark squares after deleting from another app**: pictures deleted elsewhere (e.g. in another gallery) stayed as
  empty squares until the app was restarted, because Android drops change notifications while the app is in the
  background. The gallery now refreshes whenever it comes back to the foreground.

## [1.0.4] — 2026-11-01

### Fixed
- **Stretched photo after cropping**: right after replacing a photo with a smaller (cropped) version, the viewer drew it
  with the old size until it was reopened. The image now takes its new size immediately.
- **Video controls covered by the action bar**: the player's built-in controls sat under the Share / Edit / Move bar,
  so pausing or moving the progress bar could fail. The viewer now has its own controls (play/pause, progress bar
  and time), laid out right above the action bar. A tap shows or hides everything together, and the controls
  hide after 3 seconds of playback.

### Changed
- **Sharper GIFs**: edge-aware dithering (full dithering in smooth areas, much less on text and outlines) and a
  better-refined palette. On a detail test image, errors on details drop by 6% and on text by 12%, with gradients
  just as smooth.
- **Video to GIF**: frames are reduced in sharp halving steps instead of a single bilinear resize, and the sizes are
  now 320, 480, 720 and 1080 px (was up to 640). A note warns that large GIFs are heavy.

## [1.0.3] — 2026-10-30

### Added
- **Trash**: a Trash folder at the end of the Albums tab lists deleted items with the days left before Android
  removes them. Restore them, delete them for good, or empty the trash. It can be hidden in Settings.
- **Signed APKs on GitHub**: each version is published on the Releases page, signed with a release key.
- **Straighten** photos and GIFs by any angle (−45° to 45°) with a slider, on top of the 90° turns.
  The image zooms in automatically so no empty corners show; the preview updates live.
- **Search in the Albums tab**: filters folders by name as you type (ignores case and accents).
- **30 and 50 fps** for GIF export. 50 fps is the GIF maximum: frame delays are stored in
  hundredths of a second, and players slow down anything shorter than 2/100 s.

### Changed
- **Better GIF quality**: Floyd–Steinberg error diffusion instead of ordered dithering, and a finer,
  refined palette. Gradients are smoother and color blotches are gone (perceived error halved
  on natural gradients), for files about 5–10% larger.
- GIF export now defaults to 15 fps.
- **Instant refresh**: deleting, replacing, moving or copying updates the screen right away instead of
  waiting for Android's change notification. A replaced photo fades from the old to the new version
  with no black frame or second reload, and deleted items vanish without a fade-out.

### Security
- "Edit with", "Open with" and "Share to" now only accept `content://` files. A `file://` path sent by another app
  could point into Gallery's private storage, and saving or sharing it would have leaked those files.
- The GIF decoder refuses images declaring an absurd size (over 50 megapixels) instead of running out of memory,
  and the GIF editor closes with a message when a GIF can't be opened.
- Release workflow: third-party actions pinned to exact commits, the GitHub token no longer kept on disk during
  the build, and the decoded signing key deleted at the end of every run.

## [1.0.2] — 2026-10-30

### Added
- **Export videos as animated GIFs** (up to 15 seconds), using the current trim, crop, rotation and mirror.
  Choose the size (320, 480 or 640 px), the smoothness (10 or 15 fps) and whether it loops.
  The GIF plays at the same speed as the video and is saved as a new image next to it.
- **GIF editor**: crop, rotate and mirror GIFs like photos, change their speed (0.25× to 4×) and turn looping on or off.
- **Animated GIFs** now play in the viewer.
- **Search when moving files**: a search bar (ignores case and accents) and an A → Z / Recent sort in the "Move to…" list.
  When nothing matches, the list offers to create a folder with that name.
- **Open and edit from other apps**: the app now appears in "Edit with" / "Open with",
  and as "Edit with Gallery" in the share menu — for example from a screenshot's Share button.

### Changed
- Saving tries to write directly before asking Android for permission, which avoids a confirmation
  when the other app (e.g. the screenshot tool) already allowed it.
- Files are flushed to storage when saved, so a save can't leave an empty file if the phone shuts down right after.

## [1.0.1] — 2026-10-29

### Changed
- Trim, crop and rotate can be combined in one editing session:
  rotating a photo or video keeps the crop instead of resetting it.
- The video preview shows the cropped result while trimming or rotating.
- A dot on the video tools shows which edits are active.

## [1.0.0] — 2026-10-29

### Added
- Photos view grouped by day, with sorting (date, name, size, random), filtering (photos/videos) and 2–6 columns.
- Albums view, sorted by date modified, date created or name.
- Full-screen viewer with zoom and video playback (muted in split screen).
- Multi-select by long-press and drag, with auto-scroll; select a whole day or everything.
- Move to another folder or a new one, share, and delete (to trash).
- Photo editor: crop (free or fixed ratios), rotate, mirror; EXIF data kept.
- Video editor: trim with live preview, crop, rotate, mirror.
- Save as a copy or replace the original, set separately for photos and videos.
- Settings: theme (system/light/dark, pure black, wallpaper colors), start tab, video options,
  photo quality, keep location, delete confirmation, media management permission.
- English and French, following the system language.
- No internet permission, no trackers.

[1.2.2]: https://github.com/Yalaouf/gallery-android/compare/v1.2.1...v1.2.2
[1.2.1]: https://github.com/Yalaouf/gallery-android/compare/v1.2.0...v1.2.1
[1.2.0]: https://github.com/Yalaouf/gallery-android/compare/v1.1.6...v1.2.0
[1.1.6]: https://github.com/Yalaouf/gallery-android/compare/v1.1.5...v1.1.6
[1.1.5]: https://github.com/Yalaouf/gallery-android/compare/v1.1.4...v1.1.5
[1.1.4]: https://github.com/Yalaouf/gallery-android/compare/v1.1.3...v1.1.4
[1.1.3]: https://github.com/Yalaouf/gallery-android/compare/v1.1.2...v1.1.3
[1.1.2]: https://github.com/Yalaouf/gallery-android/compare/v1.1.0...v1.1.2
[1.1.0]: https://github.com/Yalaouf/gallery-android/compare/v1.0.5...v1.1.0
[1.0.5]: https://github.com/Yalaouf/gallery-android/compare/v1.0.4...v1.0.5
[1.0.4]: https://github.com/Yalaouf/gallery-android/compare/v1.0.3...v1.0.4
[1.0.3]: https://github.com/Yalaouf/gallery-android/compare/v1.0.2...v1.0.3
[1.0.2]: https://github.com/Yalaouf/gallery-android/compare/v1.0.1...v1.0.2
[1.0.1]: https://github.com/Yalaouf/gallery-android/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/Yalaouf/gallery-android/releases/tag/v1.0.0
