# Part 4: Contacts and calls

**Built on 1 January 2027, not tried on a phone.** Tested against stand-ins for Android's contacts and call log: 1,000 contacts and 2,000 calls copied, erased and brought back the same, stopped in the middle, twice without a double. Still missing: asking about a drop of more than 30%, and bringing back Google's contacts when the account hasn't after a while (that comes with [Part 6](06-restore.md)).

**To test on a phone:** the makers' own names for "phone" and "SIM" accounts (`ContactsFrom.of`), pictures of contacts that aren't Google's, and Android 16's rule that new contacts go to a chosen cloud account (`placeForNew`).

**Goal:** contacts and the call log are copied by themselves and come back without doubles.

## Contacts

- **What's copied:** names, numbers, emails, addresses, birthdays, notes, photos, groups, stars, and which account each contact belongs to.
- **When:** when something changed, at most once a day.
- **Kept:** the last 30 copies, so a wrong delete can be undone weeks later.
- **Opening a copy** shows what changed: "4 added, 1 deleted since 12 December". Bring back all of it, or only some.
- **As a file:** any copy can be saved as a normal `.vcf` that every phone reads.

## Calls

- **What's copied:** number, name, date, length, and whether it came in, went out or was missed.
- **When:** every few hours, only new ones.
- **Kept:** all, also those Android or you delete later. "Keep deleted calls" can be turned off.

## Bringing back

1. Contacts that come with the Google account are left out, or everyone would be there twice: "312 come with your Google account. 6 were only on the phone, and are back."
2. If the account hasn't brought them after a while, Qefto offers its own copy.
3. **No doubles:** what's already there is skipped, also when a number is written with +880 on one phone and 0 on the other.
4. Nothing on the phone is overwritten.

## The screen

```
Contacts                       [on]
■ 318 on this phone · 318 safe
  Last copy yesterday, 03:12

  Copies
  Yesterday      318
  12 December    315    kept
  2 December     316

  [ Bring back ]   [ Save as file ]
```

## Permissions

Reading contacts and calls when each is turned on. Writing only when something is brought back.

## Loopholes

| Loophole | Fix |
|---|---|
| A mistake deletes contacts, and the backup copies that | Older copies stay |
| A sync app empties all contacts at once | A drop of more than 30% is asked about: "268 contacts are gone. Was that you?" |
| The same person from two accounts looks like two | They're joined the way Android joins them, not by Qefto |
| Contacts are other people's numbers | Only used for the backup, encrypted, never in the log |

## Files

`phonecopy/ContactsCopy.kt`, `phonecopy/CallsCopy.kt`, `phonecopy/SameNumber.kt`, the manifest, `PRIVACY.md` and `PRIVACY.bn.md`, the agreement in the app.

## Done when

1,000 made-up contacts and 2,000 calls are copied, erased and brought back the same, twice in a row without a double. The new privacy policy is in the app before this part is released.
