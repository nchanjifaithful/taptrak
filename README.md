# TapTrak

A lightweight Android tool that walks through an app by itself and **screenshots
every new page and any new UI an interaction reveals**. It's meant for QA, regression
and accessibility testing of **apps you own or are authorised to test**.

- No third-party libraries, only the Android framework, so the APK stays tiny.
- Pick the app from a list of what's on the phone.
- Control the run from a floating panel, and stay in charge of sign-ins and permissions.

## Where screenshots go

Everything is in the phone's gallery and file manager:

```
Pictures/TapTrak/<App name>/<Folder>/<Subfolder>/001_<Screen title>.jpg
```

Pages that scroll are also saved whole, as one tall image next to their screenshot:
`001_<Screen title> (full page).jpg`. With **Record transition clips** on, each tap that
opens a new screen is also saved as a short video beside that screen's screenshot:
`001_<Screen title> (clip).mp4`. Both are set in **Options** on TapTrak's main screen.

Folders follow the path taken through the app: `Home` for the app's main screen (the first
one with a bottom tab bar), one folder per tab inside it, and a subfolder for each screen
opened from there. When the app opens on something else first, such as onboarding or a
splash, those screens go in `Start`.

Text files use the same folder names and go in the app's own storage, at
`Android/data/com.taptrak/files/TapTrak/<App name>/`. Uninstalling TapTrak deletes them.

The same place holds **`App map.txt`**, the app's structure as a tree: every screen found,
indented under the screen it was first opened from, with the element tapped to open it and
its screenshot's path. Under each screen it also lists what changes that screen in place and
which elements lead to screens listed elsewhere. It's rewritten as the run goes, so a stopped
run still has one.

A new run in the same folders continues the numbering, so earlier runs' files are kept.

## The report

When a run ends, TapTrak writes a report to `Download/TapTrak/<App name> <date> report.html`
and adds **Open report** to its main screen. It's a single page that opens in any browser
and can be shared as one file, since the thumbnails are inside it:

- **Totals:** screens found, screenshots saved, how many need a look, and how many have no
  screenshot.
- **Flow map:** the whole app as a tree, from the first screen on the left to the deepest on
  the right, with each line labelled by the tap that opens the next screen. Tap a screen to
  see the path to it and where it leads; ± folds a branch away. Search finds a screen by name,
  **Thumbnails** shows the map as screenshots, and it pans and zooms with the mouse, a pinch
  or the buttons.
- **Tap targets:** an enlarged screenshot shows a numbered box on everything TapTrak found to
  tap, and a key saying what each one opened, whether it changed the screen in place, or
  that it wasn't tried.
- **Needs a look:** screenshots that may not show the screen as a user would see it, each
  with the reason in plain words and the taps that lead to it.
- **All screens:** the app's structure as a tree, with a thumbnail of each screen (tap to
  enlarge), the element that opens it, its screenshot's folder and file, and links to the
  other screens it leads to. Filters show only the screens that need a look, or only the
  ones captured fine.

A screen is flagged when its screenshot came out **Blank** (a single colour: the screen hadn't
drawn yet, or the app blocks screenshots of it), was taken **Offline**, shows a **Load error**
such as "Couldn't connect", was **Still loading** after 15 seconds, was **Still moving** (an
animation or video that never stopped, so the shot may be caught mid-change), or has **No
text** on it.
Screens that looked identical to the previous screenshot are listed as **Same as another**.

Beside the report, `<App name> <date> map.json` holds the same structure for other tools: every
screen with its folder, screenshot, outcome and parent, and every tap target with its position
on the screenshot and the screen it leads to.

### Sharing a run

After a run, **Share as PDF** and **Share as ZIP** on TapTrak's main screen write the run to
`Download/TapTrak/` and open the share sheet:

- **PDF:** a cover page with the totals and a contents list of every screen, then one page per
  screen with its screenshot, the numbered tap targets drawn on it, and the key.
- **ZIP:** `INDEX.md`, the report, `map.json`, `App map.txt`, and the run's screenshots,
  full-length images, clips and text files, in their folders. `INDEX.md` is the app's map in
  Markdown: the tree of screens, then each screen with its screenshot shown inline, the way
  there, and what each tap target does, linked to the screen it opens. Android keeps text
  files out of the Pictures folder, so the index lives in the ZIP rather than beside the
  screenshots.

Any earlier run can be shared the same way from its page in the **Library**.

## Capturing an app again

A new run of an app captured before goes into the same `Pictures/TapTrak/<App name>/`
folders. Numbering carries on after the files already there, so nothing is overwritten, but
the folders then hold both runs. Each run's report, `map.json`, PDF and ZIP are separate, named
with the date and time, and hold only that run's screenshots. The **Library** lists each run on
its own.

## Screens that load from the internet

- **New screens get time to load.** While a screen shows a spinner or a line such as
  "Loading…", capture waits up to 15 seconds for it to finish. Screens already captured get
  3 seconds, since they're only passed through.
- **Offline, the run pauses.** If the phone loses its connection, the panel says so and the
  capture continues by itself once it's back. Tap ⏭ to carry on offline instead; the report
  marks screens captured that way.
- **Pages that fail to load get one retry.** If a screen says it couldn't load and offers
  Retry, Try again or Reload, TapTrak taps it once before capturing what's there.

## How it scans an app

| Behaviour | How it works |
|---|---|
| **Order** | It builds a map of screens. On each screen it tries untried elements in priority order, and scrolls on to the end of the page whenever there's more to try below. Then it heads for the nearest unfinished screen along taps it already knows, from wherever it is. When no known taps lead there it presses Back, and then reopens the app and routes from wherever the app opens. |
| **Screenshots** | One per distinct screen: its layout and title. Each is taken once the screen has stopped moving: two frames 160 ms apart must match pixel for pixel, so a fade, blur or slide between screens isn't captured halfway. A screen still changing after several seconds is captured as it is and marked in the report. A page scrolled further down counts as the same screen. |
| **Full-length screenshots** | A page that scrolls is scrolled to its end, and the steps are joined where they overlap. Bars that stay put, such as a title bar or the system's gesture bar, appear once. Very long pages stop at 14,000 pixels. |
| **Skipped** | Further list rows once ten pages from that list share a layout, or once a row opens the same page another row of that list opened. Also skipped: elements that lead to fully explored screens, and blank or protected windows. |
| **Repeated items** | Four or more items on a screen of the same kind, id and size, such as licence rows or calendar days, form a set; so do narrow items of the same height, such as category chips. A row cut off at the edge of the screen counts with its full-size neighbours. Three are opened; if they all open the same kind of screen, the rest of the set is skipped. Items that change the screen in place, like the rows of a settings menu, are all tried, since each does something of its own. Items that lead out of a set, such as "Custom…", "See all" or "Add", are always tried. Turn on **Open every repeated item** to open them all. |
| **Screen text** | Each screenshot gets a matching `.txt` of the text on that screen. |
| **Speed** | It waits for each screen to settle before capturing or tapping, and saves in the background. |
| **Screens with little to tap** | Games, web and video content, and screens that show almost no text, are also tapped on a grid of points. |
| **Flutter and Compose apps** | Screens are told apart by their title and the controls they offer, since these apps expose no view ids. A row of tappable items along the bottom counts as tabs. |
| **Whole app** | The run ends when no reachable screen is unfinished, the screenshot limit is reached, or the app has been reopened 250 times. With **Whole app, no limit** there is no screenshot limit and the app may be reopened 1000 times. |
| **Forms** | Text fields get a value that suits them, from their type, hint, label and id: an email address, a phone number in the format the hint shows, an amount, a name, an address, a date or a URL. Password, PIN, one-time-code and card fields are left empty. |
| **Never tapped** | Anything that logs out or deletes, a button labelled exactly Pay, Buy, Send, Confirm, Place order, Subscribe, Checkout, Call, Block or Reset, and language choices such as English or Français, which would switch the app's language and capture it all again. |

Because it presses switches and tries every element, run it on a test account: it can
change the app's settings and data.

## Release notes

Every release lists what changed, from the newest section of
[CHANGELOG.md](CHANGELOG.md) and the commits in that build.

## Sign-in and permission requests

- **Sign-in screens** (password or one-time-code fields, or "continue with" buttons):
  the screen is captured once, while empty, and the crawl pauses. Sign in and it
  continues by itself, or tap ⏭ to skip that screen.
- **Permission requests from the app:** the crawl waits for your answer, then shows
  whether it was granted. Since Android 14 the request's contents are hidden from TapTrak,
  so it recognises the request as a window it can't read sitting in front of the app. ⏭ dismisses the request.
- **Passwords** are never filled in. Text files record whatever a screen shows, which
  can include what's displayed in a sign-in field.

These are detected from what's on the screen, so an unusual sign-in screen may not
be recognised. Use Pause if the crawler carries on past one.

## The floating panel

It's hidden for the instant of each screenshot, so it never appears in one. Drag to
move it, and tap it to collapse or expand.

| Button | What it does |
|---|---|
| ⏸ / ▶ | Pause or resume. While paused you can use the app freely. |
| ⏭ | Appears while waiting on you: skip the sign-in screen, dismiss the permission request, or carry on without an internet connection. |
| ↻ | Restart. Deletes this run's screenshots (earlier runs are kept, and text files aren't deleted) and starts over. |
| ⏹ | Stop and return to TapTrak. |

## Deliberate limitation: no `FLAG_SECURE` bypass

Windows that set `FLAG_SECURE` (banking apps, DRM video, some login screens) opt out
of screen capture at the OS level and capture as black. TapTrak skips those frames
and does not defeat the protection (no Xposed/LSPosed hook, no root requirement).

## Permissions it requests, and why

The setup list ticks each item as it's accepted.

- **Accessibility service:** reads the layout, performs taps and shows the panel. You
  enable it manually in Settings > Accessibility. On Android 13+, if it's greyed out,
  open TapTrak's App info, tap ⋮ and choose **Allow restricted settings**.
- **Screen capture** (`MediaProjection`): choose **Entire screen** in the dialog.
- **Notifications** (optional, Android 13+): shows the capture notification.
- **Storage** (Android 9 and older only): saves to `Pictures/`.
- **All-apps visibility** (`QUERY_ALL_PACKAGES`): fills the app list.
- **Network state** (granted automatically): pauses the capture while the phone is offline.

## Building it

### 1. Cloud build + Release (nothing to install)
Every push to `main` runs `.github/workflows/build.yml` on GitHub's servers and
publishes **TapTrak.apk** to the repo's **Releases** page.

### 2. Android Studio / Gradle
Open the folder in Android Studio and Run, or:
```
./gradlew assembleDebug
```
APK: `app/build/outputs/apk/debug/app-debug.apk`.

Unit tests (the report, the Library's history and file naming) run on the JVM, no device:
```
./gradlew testDebugUnitTest
```
The cloud build runs them before every build.

### 3. Standalone tools (no IDE, no Gradle)
Install the official *command-line tools* + a *build-tools* package, point the
variables in `build-standalone.sh` at them, and run it. Produces `TapTrak.apk`.

## Using it

1. Install the APK and open it.
2. Accept the setup items.
3. Choose an app and type the maximum number of screenshots, or turn on
   **Whole app, no limit** to keep going until every screen TapTrak can reach is captured.
   On a large app that can take hours.
4. Tap **Start capture** at the bottom of the screen. TapTrak returns with a summary when the
   run ends.

Two more ways to start sit just above it:

- **Continue** appears when a run was stopped, or ended before it finished. It
  picks up with the screens already found and goes on to the ones not yet explored. The run's
  progress is saved after each screenshot, so even a run cut short by a crash can continue.
- **Start from a screen** opens the app and waits. Go to the screen you want to start from,
  then tap ▶: TapTrak explores everything reachable from there, without reopening the app,
  and stops when Back leads above that screen.

**Library**, the second tab, lists every app captured, newest first. Tap one to see its runs:
pick a run, and its screenshots are shown in sections by where they sit in the app, with any
that need a look first. Tap a screenshot to view it full screen; swipe for the next. **Tap
targets** outlines everything TapTrak found to tap: blue opens another screen (tap it to go
there), amber changes the screen in place, grey wasn't tried. The Library keeps a copy of
each run's `map.json` in TapTrak's own storage; the screenshots stay in Pictures, so a
screenshot deleted from the gallery is gone from the Library too.

> Use this only on apps you own or have permission to test. Driving or capturing
> someone else's app or account without authorisation may be unlawful.

## Signing
Cloud builds are signed with one permanent key, held in the repo's
`TAPTRAK_KEYSTORE_BASE64` and `TAPTRAK_KEYSTORE_PASSWORD` secrets, so each release
installs as an update over the last. If that key is lost or replaced, the app has to
be uninstalled before the next install. Builds fail rather than use another key if
the secrets are missing. Local builds use the debug key.
