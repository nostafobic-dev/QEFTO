# Part 14: The fifth side

**Goal:** Switch gets its place beside Media, Hub, Cloud and Files. **Decided with the demo on 1 January 2027, and built before Part 2,** because nothing else opens Switch.

The logo has four pieces, one for each side. The logo itself doesn't change: it's on every home screen. **A piece can have one more side on its back.** Switch is on the back of Cloud; the other three pieces are as they were.

## How it works

Holding the logo opens the sides, as before. Then:

- **Slide to a side and let go:** it opens, as before.
- **Rest on Cloud:** after a quarter of a second the piece begins to grow and lean, and after two thirds of a second it's ready. Let go then, and it turns over and opens Switch.
- **A flick outwards** turns it too, once it has begun to grow. In the open menu, so does a quick swipe outwards on the piece.
- **Its second name,** "Switch" under "Cloud", turns it at once: by a tap, or by sliding onto it.
- **Sliding off** takes it back.

The words above the logo always say where letting go leads: "Cloud · Keep holding for Switch", then "Switch · Let go to turn it over".

## Your sides

The button at the upper right of the open logo opens a page with the same logo. A tap on a piece shows what's in front and on its back. Any side can come to the front, a piece can be turned over for good, and the back can move to another piece. **As it was at first** puts everything back.

More sides can be added the same way, without a new place for each.

## What else knows about five sides

- The switch at the top of Settings.
- The welcome tour, the tips and each side's first visit.
- README, guide, install page and store texts, in both languages, **with the first version that has Switch.**

If a version of Qefto has only four sides, no piece has a back and nothing looks missing.

## Loopholes

| Loophole | Fix |
|---|---|
| Letting go is also how a side is picked, so someone who stays on Cloud a little lands in Switch | It takes 0.65 s, the piece grows meanwhile, and the words say where letting go leads. Before that it's always Cloud |
| A finger sliding across Cloud to another side | Only resting counts: a finger that keeps moving starts over |
| Someone can't hold and slide | The second name is a button of its own, for taps and for TalkBack |
| The sides were moved and nobody knows where Switch is | Its name stands on its piece, in front or behind; **As it was at first** |

## Files

`ui/shell/SidePlaces.kt` (which side is where), `SidesMenu.kt` and `SidesTurn.kt` (the open logo, the piece that turns), `SidesPage.kt` (Your sides), `ui/shell/Destination.kt` (`Side`), `AppChrome.kt`.

## Done when

Every side is reached by slide, by tap and by TalkBack, and the tests for wrong side switches still pass. **Still to do: a real hand.** A test can rest for exactly half a second; people can't.
