# Changelog

Each release's notes are built from the newest section below, followed by the
commits in that build. Add a section here when a change is worth describing.

## 3.5

- **A map of the whole app in the report.** The report opens with a tree of every screen,
  from the first on the left to the deepest on the right, each line labelled by the tap that
  leads on. Fold branches, search by name, switch to thumbnails, and tap a screen to see the
  path to it and where it goes.
- **Numbered tap targets.** An enlarged screenshot in the report marks everything TapTrak
  found to tap, with a key saying what each one opened.
- **`map.json`.** The app's structure, screens and tap targets in a file other tools can read.
- **Deeper exploration.** Pages are scrolled to their end on every visit instead of twice a
  run, a scrolled page is no longer filed as a new screen, the tallest list is scrolled rather
  than the first carousel, and a run gives up later on screens that are hard to reach.
- **No more screenshots caught mid-transition.** A screen counts as still only when two
  frames match pixel for pixel, and a slow fade or blur gets several more seconds to finish.
  Before, a transition longer than about ¾ of a second could be saved halfway. A screen that
  never stops moving is marked **Still moving** in the report.
- **Whole app, no limit.** An option to drop the screenshot limit and explore until every
  reachable screen is captured, reopening the app up to 1000 times to get there.
- **Full-length screenshots.** Pages that scroll are also saved whole, as one tall image.
- **Smarter form filling.** Fields get an email, phone number, amount, name, address or date
  that suits them, instead of "test" everywhere, so forms that check their input let the run
  through. Password, PIN, one-time-code and card fields are left alone.
- **Continue a stopped run, or start from a screen.** A stopped or interrupted run can carry
  on where it left off. Or open the screen you care about and explore only what's below it.
- **Transition clips.** Optionally, each tap that opens a new screen is saved as a short video.
- **Share a run as PDF or ZIP.** The PDF has a page per screen with its tap targets marked;
  the ZIP holds everything the run produced, with an `INDEX.md` at the top that maps every
  screen to its screenshot, so the ZIP reads as a handover of the whole app.
- **Repeated items are sampled, not all opened.** In a set of four or more items that look
  alike, such as categories, list rows or calendar days, three are opened; if they all lead to
  the same kind of screen, the rest are skipped. **Open every repeated item** turns this off.
- **Library.** Every run is kept. The new Library tab lists each app captured, with its runs
  and latest screenshots. Open one to browse a run's screenshots in sections, share it, or
  view them full screen, where **Tap targets** shows what was found to tap and tapping one
  jumps to the screen it opens.
- **Easier to start.** Start new run, Continue and Start from a screen now sit together at
  the bottom of the Capture tab, and setup folds away once everything is granted.

## 3.4

- **A report for every run.** When a run ends, TapTrak saves an HTML report in
  `Download/TapTrak/` and offers to open it. It lists every screen found in the app's
  structure, with thumbnails, and puts first the screenshots that may not show the screen as
  a user would: blank, taken offline, showing a load error, still loading or empty.
- **Waits for screens that load from the internet.** A new screen showing a spinner or
  "Loading…" gets up to 15 seconds to finish before it's captured. Before, a spinner only
  counted on near-empty screens, and the wait gave up after about two seconds.
- **Pauses while offline.** Without a connection the run waits, and continues once the
  phone is back online. ⏭ carries on offline.
- **Retries pages that fail to load.** A screen that says it couldn't load and offers Retry
  gets one tap on it before it's captured.
- **Blank screens are reported.** Screens that capture as a single colour used to be dropped
  without a trace. The report now lists them.

## 3.3

- **Flutter and Compose apps are explored properly.** Their screens expose no view ids and
  put their text in descriptions, so most screens looked identical and were never captured,
  and every file was named "Main". Screens are now told apart by their title and controls,
  titles are read from descriptions, and a row of tappable items along the bottom counts as
  tabs. On a Flutter test app a run went from 7 screens to 54.
- **Permission requests are noticed again on Android 14+.** Android hides their contents from
  TapTrak, so the crawl carried on without pausing and counted no permissions. It now spots
  the hidden window in front of the app and waits for your answer.
- **It no longer gets lost after onboarding.** It used to return to unfinished screens by
  reopening the app and replaying taps from the first screen it saw, which fails once an
  onboarding or sign-in screen stops appearing. It now follows the taps it knows from wherever
  it is, and the run no longer ends early after dozens of relaunches.
- **App map.** `App map.txt` shows the app's structure as a tree of screens, the taps between
  them and each screenshot's path.
- **Menus are walked in full.** A row that changes its screen in place, such as a switch, no
  longer makes the rest of its list count as already explored.
- **Fewer wasted taps.** Labels showing live values ("Amount 12,345") count as one element,
  bottom-sheet scrims aren't tapped, and blind grid taps are kept for games, web content and
  near-empty screens.
- **Help pages no longer stall the run.** Only a Play services screen that asks you to sign in
  or choose an account pauses the crawl.
- **Runs don't overwrite each other's text files.** A new run continues each folder's numbering.
- **Language choices aren't tapped.** Picking another language made the crawl capture the
  app a second time in that language.
- **The main screen gets its own folder.** The first screen with a bottom tab bar goes in
  `Home`, and screens shown before it, such as onboarding, go in `Start`. The main app used to
  sit eight folders deep under the onboarding steps that first led to it.

## 3.2

- **Lists are followed further.** A list's rows now open up to ten pages sharing one
  layout, up from five, before the remaining rows count as the same page.

## 3.1

- **Pages that share a layout are no longer merged.** A page's title is part of its
  identity again, so pages like "Notifications" and "Privacy" built from one template
  each get a screenshot.
- **Long lists still stay short.** Once a list's rows have opened five pages sharing
  one layout, the remaining rows count as that same page.
- **The settle check now hears content changes.** The service receives content-change
  events, so it can tell when an app has stopped updating before capturing.

## 3.0

Rebuilt as a navigation-graph crawler. No more transition-UI screenshots.

- **Screens are a graph of nodes.** A node is identified by its structure — activity,
  view ids, role skeleton and selected tabs — not its text, so the same layout with
  different data is one node and every list row leads back to a single detail node.
- **Actions are edges.** The engine always picks the untried element most likely to
  reach a node it hasn't seen, and skips any element whose edge already leads to a
  fully-explored screen, so it stops grinding on lists and dead ends.
- **Settle gate kills transition frames.** After each action it waits for accessibility
  events to fall silent, the view tree to be stable across polls, and no spinner to be
  present, then confirms with two still frames before saving. Mid-animation and
  half-loaded frames are rejected and retried.
- **Hybrid navigation.** To reach the next unexplored screen it tries Back first, and
  when Back fails or it ends up somewhere unexpected it relaunches and replays the
  recorded tap-path to the target.
- One clean screenshot per screen, each with its matching on-screen-text `.txt`.
  Sign-in and permission screens still pause for you and resume afterwards.

## 2.7

Capture everything, on every change.

- **A screenshot is taken on any change at all** — every state or UI change, after
  every interaction. The only frame skipped is one effectively identical to the one
  just saved (nothing changed) or a blank/secure window.
- **The screen's text is saved too.** Every screenshot gets a matching `.txt` of all
  text on that screen, written to the app's own folder at
  `Android/data/com.taptrak/files/TapTrak/<App>/<Folder>/` (same names as the images).
- **No folder-depth limit** — folders mirror the full path taken into the app.
- **It keeps going until the app is exhausted,** rather than stopping after a quiet
  spell. Sign-in and permission screens still pause for you and resume afterwards.

## 2.6

Explore the whole app, not just the first few screens.

- **Every element is tapped again** — every button, text field, list row and tab.
  The one-row-per-list shortcut from 2.5 is gone, because an app whose menus are
  lists was only being explored one branch deep, which is why runs ended after a
  handful of screenshots.
- **The crawl no longer gives up early.** The limits that could declare a run
  "complete" after a short dry spell or when it briefly lost its way are raised a
  long way, so it keeps going until there is genuinely nothing unexplored left.
- **Still one screenshot per distinct screen, no duplicates** — capture fires on
  every newly-seen layout and the image-hash dedup drops anything that already
  looks the same.
- Sign-in and permission screens still pause the run for you; it resumes on its
  own once you're through, or use the overlay to skip.

## 2.5

Broader coverage, far fewer wasted taps.

- **Lists: one row stands in for the whole list.** The crawl taps a single
  representative item, records the detail screen, and moves on instead of
  drilling into every row.
- **Scrolling is capped at two full scrolls per screen,** then the crawl leaves
  the screen — enough to reveal more content without grinding on long lists.
- **Every newly-seen screen is captured.** Capture is now gated on whether the
  screen's layout is one the crawl hasn't recorded, with the perceptual
  image-hash dedup as the final guard against duplicates. This surfaces the
  major sections and dialogs the previous structural gate could skip.

## 2.4

Captures what an interaction reveals, not the interaction itself.

- **Form input and selections no longer create screenshots** on their own.
- **If a selection or entry makes new UI appear, it's captured,** such as an extra
  field, a dropdown, an expanded section or search results.
- **New pages, dialogs and tabs are always captured,** unless the image matches one
  already saved.
- **Scrolling is captured** when it shows a good amount of new content.
- Every element is still tried, so the walk reaches just as much of the app.

## 2.3

Captures every interaction, much faster.

- **A screenshot after every interaction:** each tap, text entry, toggle and scroll.
  A screenshot is only dropped when the image matches one already saved.
- **Full depth-first walk.** Every element on every screen is tried, including all
  list rows and switches. Screens no longer merge unless they match exactly.
- **Screens with little to tap** (games, web content) also get tapped on a grid.
- **Much shorter waits.** It moves on as soon as the screen stops changing, and saves
  in the background.
- **Features are gone.** Folders simply follow the path taken through the app.
- **Screenshots are now JPEG**, which saves far faster than PNG.
- **Default maximum is now 10000.**

## 2.2

- **Updates now install over the existing app.** Every build used to be signed with a
  new temporary key, which caused the "package conflicts" error. Builds now share one
  permanent key.
- **One last uninstall needed.** Remove the old version once before installing this
  one. Later updates install directly.

## 2.1

Scans the whole app, for app inventories.

- **Tabs are now opened.** Each tab is its own journey with its own folder: its
  content is explored to the end before moving to the next tab. Bottom-bar tabs were
  being skipped as if they were toggles.
- **Every new screen is captured.** Screens are told apart by title, selected tab,
  activity and layout, so similar-looking screens no longer merge. Small changes on a
  screen, such as scrolling or new list rows, are still ignored.
- **No per-feature cap.** The old limit of 15 screenshots per feature is gone.
- **The crawl no longer ends early.** When Back leaves the app, it reopens the app
  and goes back to whatever is unexplored.
- **Lists are walked further.** A list is only skipped once its rows clearly lead to
  the same kind of page, as in a news feed.
- **Fewer buttons avoided.** Screens like "Payments" or "Send money" are now opened.
  It still won't tap exact labels that commit an action, such as Pay, Buy, Send or
  Confirm, or anything that logs out or deletes.
- **Maximum screenshots is now a number you type.** The default is 1000.
- **Every release now includes a log of what changed.**

## 2.0

- Screenshots are grouped by feature in `Pictures/TapTrak/<App>/<Feature>/`.
- Added a list of installed apps to choose from.
- Added a floating panel to pause, restart and stop.
- The crawl waits for you on sign-in screens and permission requests.
- The setup list ticks each permission as it's accepted.
- Redesigned the interface, with light and dark themes.

## 1.0

- First release: explores an app and saves screenshots.
