# Part 14: The fifth side

**Goal:** Switch gets its place beside Media, Hub, Cloud and Files. **To be decided in the demo.**

The logo has four pieces, one for each side. The logo itself doesn't change: it's on every home screen.

## Three ways

**A. The empty middle (recommended).** The four pieces turn around an empty space. When the logo is held and opens, a small fifth piece appears there: Switch. Everywhere else the logo looks as it does now.

- It fits the meaning: Switch keeps the other four safe.
- Today the middle picks nothing, so nothing else has to move.
- **The catch:** a finger sliding from one side to the opposite one passes over it. So the middle is chosen only when the finger rests there for a moment or lets go there.

**B. A row under the open logo.** Clear and easy to hit, but it looks like an extra, not like a side.

**C. Five pieces when open.** The four move together to make room for a fifth. All five are equal, but the open logo isn't Qefto's logo any more.

## What the demo has to show

- A with a real finger: sliding to all five without picking Switch by mistake, 20 times.
- The middle piece's shape, its icon and its name, in both languages.
- A plain tap, for people who can't hold and slide. The five names are read out by TalkBack.
- Left-handed, one-handed and on a small phone.

## What else has to know about five sides

- The switch at the top of Settings, which shows four today.
- The welcome tour, and the page that explains the sides.
- Shortcuts on the home screen icon.
- README, guide, install page and store texts, in both languages: they say "four sides".
- Switch's own colour in each of the twelve themes, only if the other sides have one.

If a version of Qefto has only four sides, the middle stays empty and nothing looks missing.

## Files

`ui/shell/Destination.kt` (`Side`), `SidesMenu.kt` (counts to four in several places), `design/QeftoMark.kt`, `AppChrome.kt`, `WelcomeTour.kt`, `SettingsScreen.kt`, the texts above.

## Done when

The demo's choice is built, every side is reached by slide, by tap and by TalkBack, and the tests for wrong side switches still pass.
