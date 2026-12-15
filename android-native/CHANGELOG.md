# BuildLedger Android patch notes

## Visual refresh (unreleased, branch `release/ledger-patch`)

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
