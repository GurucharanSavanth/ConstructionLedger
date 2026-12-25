# BuildLedger Android patch notes

## Ledger redesign and audit fixes (unreleased)

Updating keeps your data: Room stays at schema 6, and the redesign does not change what is saved, the backup format or exports.

### Screens
- **Today** shows what needs doing, where the money stands, what is planned, who is owed most and what was entered last. Each figure opens a list that adds up to it.
- **Ledger** replaces Activity and Explore, with Bills, Cash, Plans and All. Cost grouping and the plan calendar are inside it; search and settings are in the top bar.
- **Suppliers** shows balances and a billed-and-paid statement for each, with actions to pay a bill or use an advance.
- **Add** is its own button with choices grouped by what happened. Bill, payment, advance, plan, contract and work-log forms are redrawn, with a review slip before saving. Correcting a payment is a full screen.
- **Record details** for bills, payments, contracts, plans and work logs are redrawn.
- **Files** is a grid with linked badges, a drawings list, a camera button and a page for one file.
- **Settings, Categories, the project switcher, Backup and Recovery** are redrawn. Restore asks for the file first, then for a password only if the backup is encrypted.
- **Home-screen widget** for the next planned payment, with buttons to add and to pay. Amounts are hidden unless you switch them on in Settings.
- **Tablets and wide screens** have a side rail; a record or supplier account opens beside its list where there is room, and add forms show the slip alongside.
- **Large text** (1.3 and 2.0) stacks instead of clipping.
- New typeface (Figtree), colours, icons and shapes throughout.

### Fixes
- New or changed invoices share leftover paise of discount, tax and transport one at a time across lines, instead of piling them on the last line. Saved bills keep their stored shares until their total or lines change.
- Invoice charges are no longer counted twice when the first invoice line is added, a payment method is saved only when picked, and typed charges survive adding and reopening lines.
- Bill, payment, contract and plan lists order by calendar date, including restored years past 9999. New entries and legacy imports need a four-digit year.
- Ledger filters, category totals, reminder overflow and dismissal, supplier Apply across a project switch, long project names in the PDF report and damaged category IDs on legacy import are corrected.
- A bad bill number is refused without opening recovery.
- Forms put away on one tab no longer come back after an entry is saved.

### Fixes from the release review

Entries and money
- Editing keeps a lone invoice line, the chosen supplier, receipts linked meanwhile and each instalment's own categories. New entries open on today and in the project shown.
- Totals, search, exports and the calendar leave out what was deleted, cancelled or corrected.
- Changing one line of a bill brought in from the web app changes only that line's category. A category picked for a whole bill stays picked when its lines are edited.
- A bill and the planned payment saved with it are paid together, from either record or from the pickers.
- Cash already paid on a cancelled instalment counts towards the contract's agreed amount. This is stricter than before: a set of instalments that would pass the agreed amount is refused.
- A kept unfinished entry can still be saved after its receipt was deleted, its category merged, its project changed, or its bill, plan or contract edited elsewhere.
- A budget of 0 is shown as not set in the workbook and PDF too.
- A kept entry in an archived project says to unarchive the project.
- A line with no amount no longer changes which category the other lines are read as having.
- Before an advance is applied to a bill that has a planned payment, the app says the plan stays due and to cancel it if the advance covers it.
- Editing a contract says that a changed category is changed on every instalment, also on one set by itself.
- A deleted bill keeps its row in the workbook's Bills sheet with the amount left blank, so adding up the column is right.

Backup, restore and import
- A restore that fails leaves the ledger and its originals as they were, also from the Recovery screen. A phone left on that screen by the earlier fault gets its ledger back with Retry.
- A full phone at start no longer locks a healthy ledger.
- A failed or abandoned backup leaves no broken file under the backup's name, and half-finished copies from a stopped import or restore are cleared at the next start.
- On Android 8, checking a backup left a copy of its ledger in the app's private storage each time. It no longer does, and copies already left are removed at the next start.
- "Back up everything" says that kept camera photos are not in it; unreadable settings no longer block a backup.
- Deleting a project permanently also removes what was imported for it.
- Web backups with a file of no type, a plan under another supplier than its contract, or plans above the contract import or name the record that stops them.
- Large projects can still be backed up: the records limit is raised.
- Bringing in a web backup keeps the phone's reminder and archive settings, and reads an empty value there as empty, not as the word "null".
- A restore from the Recovery screen that is stopped just after saving keeps what it restored, and edits kept from before it cannot overwrite it.
- Web backup pickers also accept files a provider labels as x-zip-compressed.
- On Android 8 to 10, a power cut during the very first restore could leave an empty note behind that stopped every later restore. No ledger was lost by it, and it can no longer happen.

Phone and screens
- "Save entry" on the review page stays where it is while the keyboard closes, so a quick tap no longer misses it.
- Sections open at once instead of growing. On a slow phone the growing could restart on every frame and keep the screen redrawing.
- In-app updates work on Android 9 and 10. Those phones need this release installed over the app by hand once.
- System buttons stay visible on Android 8 to 14, dialogs scroll, long messages open in a box, and large text, right-to-left languages and screen readers are corrected.
- A slow outside file can be cancelled. Files keep their own names when opened in or saved for another app.
- The reminder status in Settings is true, a restore keeps reminders on, and the work timer no longer follows changes to the phone's clock.
- The update check repeats after 12 hours or a failed attempt.
- On older phones: CSV files open in the app and keep their ending in an Excel package (Android 8 to 10), a second CSV export on one day keeps its ending (8 and 9), very long receipts and PDF pages are drawn (8), and amounts have no gap after the rupee sign (8). Android 8 itself shows no more PDFs after one that is locked or damaged; the app now says so, and what to do, instead of calling a good file damaged.
- Before Android 15 a filled-in PDF form is drawn empty by the system. The viewer now says so and offers Open with.
- Turning reminders on says so when Android has the app's notifications turned off, also on Android 8 to 12.

Large projects
- Bills, suppliers, Today, searches, exports, category merges and material grouping read only what they show. The whole ledger is checked once per start of the app, not on every screen.

## Visual refresh (2026-12-15, unreleased)

The ledger redesign above replaced parts of this: Activity and Explore are now Ledger, the cost donut is gone, and the charts moved from Home into the Ledger's cost views.

### Charts
- **Cost and payments by month:** recorded cost and cash paid are shown side by side on one scale. Tap a month for its exact figures; the newest month is selected first. Months scroll sideways when the screen is too narrow for 48dp touch targets. Each month has a screen-reader description.
- **Cost over time:** a running total of recorded cost against the project budget (dashed line) on the Home budget card. The line turns red once cost passes the budget. It appears once there are two or more months of bills.
- **Cost distribution donut:** separated segments, the total in the centre, and a neutral grey for "Other".
- **Ranked cost bars** use one colour. Order and length already show rank, so colour no longer implies separate categories.
- **Palette:** the old chart colours were hard to tell apart (adjacent greens). The new five-colour set was validated for colour-vision differences and contrast on white.

### Icons and navigation
- Hand-drawn icons replaced with Material Symbols (Apache-2.0, see `THIRD_PARTY_NOTICES.md`), with filled icons for the selected tab. Purchase and other-cost entries have their own icons; back and chevron icons mirror in right-to-left layouts.
- Navigation labels no longer shrink below 10sp, header buttons are 48dp, and the side rail respects system insets.

### Fixes
- Calendar days that only had a contract or a file showed an empty list even though they had a dot; they now list those records.
- Large totals in the Home summary cards shrink to fit instead of wrapping.
- "Clear filters" on Activity appears only while a filter is active.

### Data reads (no schema change)
- Bill counts come from the project summary query, so the dashboard calculates settlement twice instead of four times.
- Activity search waits 250 ms after typing before querying, and bill totals load only for views that show them.
- Room schema stays at version 6. Proposed indexes were measured on 10,000 synthetic bills and saved about 3 to 11 ms on background reads while slowing the change-log query, so no migration was added.

### CI
- The hosted Android emulator now gets 4 GB of RAM. A reduced-memory local emulator caused "System UI isn't responding" failures in unrelated tests. Both hosted runs with it (the later one is [49485432992](https://github.com/GurucharanSavanth/ConstructionLedger/actions/runs/49485432992)) built and passed lint, unit and script checks, then failed 16 of 282 device tests. The two full runs before the change failed 16 of 269. See the emulator screen fix above.

### Verification
- Full on-device suite: 282 of 282 passed, no skips (`.tools/device-runs/20261215-115939-ordinary-0a27b530`). Unit tests: 47 run, 1 skipped (Windows symlink case). Lint and debug builds pass.
- Not verified: the real `MainActivity` status-bar icon appearance and large-font layouts beyond the existing accessibility tests.
