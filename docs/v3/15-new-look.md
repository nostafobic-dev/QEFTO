# Part 15: The new look

**Goal:** Qefto looks like Qefto and like nothing else. Calmer, finer and more its own, without losing what people already know.

**This page is a proposal.** The look is chosen in the demo, with real screens side by side. No code before that.

## What looks like other apps today

| Page | What's there | Why it looks familiar |
|---|---|---|
| **Cloud, top card** | A large number, "497 files", with Upload and Sync | The standard card of a storage app. A count of files doesn't tell you much |
| **Cloud, Safe** | A row with a lock, then a number pad | Every vault and private folder looks like this |
| **Cloud and Files, Kinds** | Two columns of tiles: icon in a circle, name, count | Almost every file manager has this page |
| **Files, top card** | "88 GB used" with a bar | The same |

## The idea that ties it together

**Solid and hollow.** The logo is solid pieces around an empty middle. Switch uses that as its language: solid is safe, hollow isn't yet. Files can use the same mark for the same question: **if this phone were gone, would this file be gone too?**

- **Switch:** the phone's outline and every row.
- **Files:** a file with a copy in your cloud has a small solid mark. One that's only on this phone has a hollow one.
- **Cloud:** no marks. Everything there is safe already. A file that's also on the phone says "On this phone", in words.
- **Hub and Media** don't use it. A mark that means two things means nothing.

## Page by page

### Cloud's top

- **Recommended: the latest things you saved,** as real pictures in a strip, with one quiet line under it: "497 files · 17 GB · last copy 14:20". What people see is their own things, not a number.
- Another way: a line of months, where each month is as wide as what you saved in it. A tap opens that month.
- Upload stays the one main button. Sync moves to pulling the page down.

### The Safe

- **Recommended: a drawer, not a row.** Its front lies across the bottom of Cloud's page, plain and closed, with a slot in the shape of the logo's middle. Unlocking slides it open upwards; closing slides it shut. While it's closed it shows nothing, not even how many files it holds.
- The PIN stays, with larger and calmer keys. The fingerprint comes first where it's turned on.
- Nothing about how it's locked changes.

### Files

- **Recommended: open with what's new,** grouped by where it came from: Camera, WhatsApp, Download, Hub. The thing you look for is often the one that just arrived.
- Kinds become one row of words with their sizes instead of a page of tiles.
- Storage becomes one slim line. A tap opens the full picture, and Clean.

### Switch

Built in the new look from the start ([Part 2](02-switch-home.md)).

### Media, Hub, Settings and the player

They follow once Cloud and Files are settled: the same spacing, marks, cards and type. Their layout stays unless something is really wrong with it.

## What "finer" means here

- **Fewer boxes.** Groups are made by space and tone. A card only where something can be tapped or moved as one.
- **Three text sizes on a page,** four at most, clearly apart.
- **One strong thing on each page.** Everything else is quiet.
- **One main button on each page.**
- **Motion explains:** where something came from and where it went. Then it's still.
- **Real content instead of icons** wherever there is some.
- **Every state is drawn:** empty, loading, waiting, no internet, an error, very long names, large text.

## What doesn't change

- The logo, and holding it to change sides.
- The twelve themes and their colours, and the fonts.
- The names of things and where the settings are.
- Qefto's own design kit. No outside design library.
- Speed: nothing may scroll worse than today on a cheap phone.

## The order

| Step | What |
|---|---|
| Demo | Cloud's top, the Safe, Files and Switch's Home: two versions each, clickable, in one light and one dark theme, English and Bangla |
| 15a | The kit: spacing, type steps, cards, the solid and hollow marks |
| 15b | Cloud and the Safe |
| 15c | Files |
| 15d | Media, Hub, Settings, the player and the Hub's web page |

15a is best built together with Part 2, so Switch doesn't have to be drawn twice.

## Loopholes

| Loophole | Fix |
|---|---|
| People can't find what they knew | Names stay. What moved gets one short tip, once |
| Pictures on Cloud's first page show private things to someone looking over your shoulder | "Hide pictures here" on the page; never anything from the Safe |
| A new look brings new bugs | One side at a time, with screenshots of before and after for every state |
| Looks good only with nice photos | Tested with documents only, screenshots only, and nothing at all |

## Files

`design/` (tokens, cards, marks), `CloudHomePage.kt`, `CloudScreen.kt`, `FilesScreen.kt`, `Explorer.kt`, `docs/DESIGN.md`, all pictures in `docs/screenshots/`, and the store pictures.

## Done when

Every page is checked at 360 dp width, with large text, in Bangla, in all twelve themes and with TalkBack. Text has a contrast of at least 4.5 to 1. The demo's choice and the built page are put side by side.
