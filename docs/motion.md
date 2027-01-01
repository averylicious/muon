# Motion and touch

How things move in Muon, what they do under a finger, and where Back leads. The point is that a new screen feels like the others without anyone comparing them.

## Springs

They live in `Motion.kt`, with Material's own expressive values. Pick by what the thing does:

| What happens | Use |
| --- | --- |
| It moves or changes size | `motionSpatial()`, which overshoots a little |
| It covers the whole screen, or is a padding, a height or a progress that settles at zero | `motionSpatialFull()`, which never overshoots |
| It appears, or changes color | `motionMedium()` |
| It disappears | `motionShort()` |
| One song's colors turn into the next one's | `motionAmbient()` |
| The floating bars move | `motionBounce()`, which follows the user's own setting |

A spring or duration of its own needs one of two reasons: the user picked that movement from a mockup (the Library's words, the song rows), or it keeps time with something else (lyrics, the beat, a staged arrival). `tools/test_ci_motion.py` lists the files that have one.

Leaving is quicker than arriving, and what leaves takes no touches.

## Under a finger

- **Buttons with a background** go from round to a rounded square while held, and back when let go. Give Material's buttons their `shapes`. A chip, a floating button or glass gets `heldShape(press)`, and Play or Pause gets `playButtonShape(playing, press)`. Keep the `contentPadding` it had, as Material's default changes along with the shapes.
- **Buttons side by side** also widen while held, and the others give way.
- **Tiles and cards** shrink a little, with `springyClick`.
- **Rows in a list** only ripple, and so does their ⋮. An animation in every row costs scrolling.
- **On** is always a squarer shape as well as a stronger color. Never color alone.

## Back

- **Holding Back shows where it leads.** Letting go goes there, and pulling back gives it up with nothing changed.
- **What grew out of something goes home to it.** The player and the pages opened from a tile become a card of their cover and title (`HeldCard.kt`), which lands in the mini player, the panel beside the list, or the tile.
- **Everything else steps aside**: pages and tabs move a little with the finger, then change places (`PageBackPeek.kt`).
- **Views inside the player** follow the finger back to the cover.
- Without a preview so far: closing search, the Connect pages, the song menu beside the cover, and leaving offline songs opened from another tab.

## On the way

- Text never crosses a picture. If its way leads over one, it fades out and comes back in its new place.
- Two surfaces that change places never let the page behind show through both.
- A surface that turns see-through loses its shadow with it.
- Corners keep their radius from start to landing, or change along the way. They don't jump at the end.

## Sideways

The same as upright, with other places: the tabs are a rail, and the panel beside the list is the mini player's home. Lists run on under the gesture bar, titles start at the top, and a full-screen preview takes the whole screen.

What two pages both have stays where it is as one gives way to the other. The player's card is on Connect and beside the Library, so the curtain closes and opens behind it.

## Before calling it done

Film it on a phone and look at the frames, held halfway, given up and let go, in both directions the phone can be held. Android's **Remove animations** must still leave everything reachable.
