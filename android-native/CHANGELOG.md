# BuildLedger Android patch notes

## Ledger redesign and audit fixes (unreleased, branch `feature/ledger-redesign`)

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

## Visual refresh (unreleased, branch `release/ledger-patch`)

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
- The hosted Android emulator now gets 4 GB of RAM. A reduced-memory local emulator caused "System UI isn't responding" failures in unrelated tests. This setting has not yet run on a hosted runner.

### Verification
- Full on-device suite: 282 of 282 passed, no skips (`.tools/device-runs/20261215-115939-ordinary-0a27b530`). Unit tests: 47 run, 1 skipped (Windows symlink case). Lint and debug builds pass.
- Not verified: the real `MainActivity` status-bar icon appearance, large-font layouts beyond the existing accessibility tests, and a hosted CI run.
