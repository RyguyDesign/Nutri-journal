# Architecture

Decisions for Nutri-journal, a single-user nutrition journal used mainly on a phone.

## 1. Static site, no build step, no dependencies

Plain HTML, CSS and JavaScript ES modules, hosted on GitHub Pages. Nothing to install, nothing to compile, and no package updates that can break the app. Node is used only to run the tests.

## 2. Installable web app (PWA)

`manifest.webmanifest` and `sw.js` let the app be added to the phone's home screen and work offline. The service worker is network-first: when online, a new deploy is picked up immediately; offline, the cached copy is used. Requests to other origins (food database, AI providers) bypass the cache.

## 3. Data stays on the device

IndexedDB holds everything. The app asks the browser for persistent storage. On iPhone, Safari can clear site data after a period without use **unless the app is added to the home screen**, so installing it is recommended. Export/import of a JSON backup is the safety net and the way to move data between devices.

Schema changes go through the `MIGRATIONS` list in `js/data/db.js`, so existing journals upgrade in place. Backups carry a `schema` number; the app refuses backups from a newer schema.

## 4. Layers

| Folder | Responsibility | Depends on |
| --- | --- | --- |
| `js/core/` | Pure calculations: BMR, TDEE, targets, scaling, totals, dates | nothing |
| `js/data/` | Storage, change events, backup | IndexedDB |
| `js/i18n/` | All user-facing text and number/date formatting | nothing |
| `js/ui/` | Screens | core, data, i18n |
| `js/foods/` | Open Food Facts lookup, label text recognition and parsing | nothing (parser is pure) |
| `js/suggest/` *(Stage 3)* | Rule-based engine and AI provider adapters | core, data |

`core` has no DOM or storage access, so every calculation is unit-tested in Node (`npm test`).

Every write in `data/store.js` emits a change event; the open screen re-renders, which is how the dashboard updates instantly.

## 5. Targets are never changed automatically

Each target stores its value and its source: `estimated` (accepted from a recommendation) or `manual` (typed by the user). Recommendations are recalculated from the saved profile, but only an explicit tap on **Use** or **Use all recommended** changes a target. When an estimated target no longer matches the recommendation, the dashboard shows a notice instead of changing it.

## 6. Calculation rules

- **BMR:** Mifflin-St Jeor.
- **TDEE:** BMR × activity multiplier (1.2, 1.375, 1.55, 1.725, 1.9).
- **Calories:** TDEE ± (weekly rate × 7,700 kcal ÷ 7), rounded to 10 kcal. Rates: lose 0.25/0.5/0.75 kg, gain 0.25/0.5 kg per week.
- **Floor:** the recommended calorie target is never below BMR. Manual targets are limited to 1,000–6,000 kcal.
- **Protein:** losing 2.0 g/kg of target weight; maintaining 1.6 g/kg; gaining 1.8 g/kg of current weight.
- **Fat:** 27% of calories, at least 0.6 g/kg of current weight.
- **Carbohydrates:** remaining calories ÷ 4.

Values are stored unrounded and rounded only for display. Displayed "eaten" and "remaining" calories always add up to the target.

## 7. Dates

Journal days are local calendar dates (`YYYY-MM-DD`), never derived from UTC, so a 23:30 snack stays on the right day.

## 8. Free features first

Everything in the app works without paying anyone. Paid AI services are optional extras added later and never required.

- **Barcodes:** Chrome on Android has a built-in barcode reader (`BarcodeDetector`), so scanning needs no library. Codes are looked up first in your own foods (instant, offline), then in Open Food Facts (free, no key). Browsers without the reader get a field to type the number.
- **Label photos:** read on the phone with Tesseract.js (German + English), loaded from jsDelivr on first use (~15 MB) and cached by the browser. The photo never leaves the phone.
- **Label parsing** (`js/foods/label-parse.js`): recognition often reads the unit "g" as "9" (`3,5 g` → `3,59`) and drops decimal commas. The parser considers the likely readings of each value and picks the combination that matches the printed calories. Values it had to reinterpret, and calories that don't match the macros (e.g. read from the per-pack column), are highlighted for checking. Missing values are left empty, never guessed. Tests run against real Tesseract output from rendered labels (`tests/fixtures/`).

## 9. Entries and foods

Each entry stores a snapshot of the values it was based on (`per`: amount, unit, kcal, macros), so changing the amount rescales it, and later edits to a saved food never change past days.

- **Per 100 g/ml:** typed from a label, scanned, or read from a photo. Portions or pieces need the size of one portion.
- **For the amount eaten:** totals for e.g. "1 sandwich". Totals of a saved food or an existing entry scale when the amount changes; freshly typed totals don't, because the amount may still be corrected.

Saved foods are matched by id, then barcode, then name + brand + unit, so the library doesn't fill with duplicates. Library foods are stored per 100 g/ml whenever the amount is a weight. Every value carries its source: *Open Food Facts*, *Package label*, *Manual entry* (or *AI estimate* later). Editing values that came from Open Food Facts marks them as manual.

## 10. Language

All text lives in `js/i18n/en.js`. Adding German means adding `de.js` with the same keys and registering it in `i18n.js`. Number inputs accept both `72.5` and `72,5`.

## 11. Suggestions (built in, free)

`js/suggest/recipes.js` holds a library of real recipes (about 70): named dishes with seasoning and proper steps, each tagged with meals, minutes, cooking method (air fryer, stove top, oven, grill, stir-fry, stew, no-cook) and cuisine. Ingredients reference the catalogue (`catalog.js`) or small extras (onion, garlic, spices, sauces) with typical values.

`engine.js` picks the next meal and its share of what's left today, keeps recipes that suit the meal, diet style, allergies, dislikes and cooking time, scales each recipe to the meal's calorie share (seasonings stay as written; eggs in whole eggs; amounts to 5 g) and never exceeds the meal's share of the carb target. Ranking favours the person's cooking styles (often / sometimes), cuisines, liked foods and, for Mediterranean, fish and legumes. Groups: quick (≤15 min), regular, high protein, light snacks, from what I have. No recipe or main protein twice on screen.

## 12. AI providers (planned, optional: an extra 'more ideas' button with the person's own key)

Claude, Gemini, Grok and ChatGPT behind one adapter interface, chosen per request with a picker. API keys are entered in the app and stored only on the device, never in this repository. The rule-based engine works without any key or connection.

## Updates on the phone

Android resumes an installed web app from memory, so it would keep running an old version until fully closed. `js/update.js` compares `version.json` with the version the page loaded, on start and whenever the app returns to the foreground: it reloads on a new version, or offers an **Update** button when a form is open. **Change `version.json` with every deploy.**

## Add food: one meal, several foods

`#/add` (`js/ui/meal.js`, logic in `js/core/meal.js`) logs one or several foods for a meal on one screen. The header subtitle shows meal, day, time and kcal left (after this meal); tapping it opens the meal, time and date fields. Six big action tiles add food: Scan barcode, Photo of label (opens `#/add/detail?…&photo=1`, which goes straight to the camera), Search (saved meals, your foods, everyday foods, online, or calories only), Recent, My meals and Calories only (name + kcal). Each food lands in "On your plate" with its typical amount; tap a row to open its amount, unit and slider. One big button saves everything ("Add 3 foods · 383 kcal"). Combinations can be saved as a meal (`kv/meals`) and added again with one tap. The single-food form with label photos and per-100 values is `#/add/detail`, also used for editing entries.

## Diet styles and fasting

`js/core/diet.js`: diet styles (Balanced, High protein, Low carb, Keto, Mediterranean, Vegetarian, Vegan) set the macro split in `recommendTargets` and steer suggestions (carb ceilings per 100 g, excluded food flags, Mediterranean preferences). Fasting plans (12:12 to 20:4, one meal a day) with an eating-window start combine with any diet. Fasts are stored in `kv/fasts` (start, end, goal); logging food ends a running fast. `kv/dietHistory` records which diet and plan applied from which day, so the journal judges each day by its own plan. The dashboard shows the fasting timer or eating window, today's diet check and streaks; the journal shows each day's check and fasts (`js/ui/diet-status.js`).

## Dashboard and nutrient detail

The dashboard (`js/ui/dashboard.js`) has one calorie card: "kcal left of target" above a bar split into protein, carbs and fat. Each section is as wide as that macro's share of the day's planned calories (`macroShares` in `js/core/diet.js`). It fills by how much of that macro's target has been eaten, and its label shows grams left. Percentages sit under the sections. A section too narrow for its label gets the label on its own line below (`macroBar` in `js/core/dash.js`). Labels go inside the fill when they fit, otherwise on the empty part.

Below the calorie card, four rings show fibre, sugar, saturated fat and salt against guide values (`nutrientGoals(targets, dietStyle)`). The values depend on the diet style. By default: fibre at least 30 g, sugar at most 50 g (never above the carb target), saturated fat at most 10% of calories, salt at most 6 g. Mediterranean and vegan: fibre 35 g and saturated fat 8%. Low carb: fibre 25 g, sugar 25 g, saturated fat 12%. Keto: fibre 20 g, sugar 15 g, saturated fat a third of the fat target.

Saving a new diet on Diet & fasting updates every target that came from a recommendation; targets the person typed in (`source: 'manual'`) are kept. Then come the fasting card, shortcut tiles (Journal, Recipes, Diet & fasting) and Add food.

Fibre, sugar, saturated fat (`satFat`) and salt are optional fields, in grams, on `per`, on entries and on saved foods. A missing field means "not known", never zero.
- They come from Open Food Facts (`off.js`; sodium × 2.5 when salt is missing), from label photos (`label-parse.js`; read only when clearly printed, and capped by carbs or fat), from built-in foods (`js/foods/extras.js`: typical values) and from recipes (summed from the main ingredients).
- Entries saved earlier get typical values on the dashboard when their name matches a built-in food and their weight is known (`withTypicalExtras`). Stored data is not rewritten.
- When some of the day's entries have no values, the rings card says how many.

Nutrient colours are tokens in `css/app.css` (`--protein`, `--carbs`, `--fat`, `--fibre`, `--sugar`, `--salt`, `--on-fill`).

## Screens: Diet & fasting, Me, dashboard tiles

The tab bar is Dashboard, Journal, Recipes, Diet, Me.

- **Diet & fasting** (`#/diet`, `js/ui/diet.js`): diet style and fasting plan (single-choice chips with radio semantics), eating-window start with a 24-hour bar, dietary preferences, allergies and dislikes, daily targets (`targetsCard`, moved from Profile), a link to Foods I like and cooking styles (`#/tastes`), and diet history. Saving merges these fields into the stored profile.
- **Me** (`#/profile`, `js/ui/profile.js`): body, goal and backup only. Saving merges into the stored profile and keeps the diet, fasting and food-preference fields.
- **Dashboard tiles** (`#/tiles`, `js/ui/tiles.js`; logic in `js/core/tiles.js`):
  - Each tile can be ticked on or off and moved up or down. The choice is saved in `settings.dashTiles = { order, off }`.
  - `tileLayout` repairs saved data: unknown ids are dropped, and tiles added later appear at the end with their default on/off.
  - Wide tiles take a row each; neighbouring small tiles (shortcuts) share a row, three at most.
  - Tiles: calories and macros bar, nutrient rings, nutrient table, meals today, fasting and diet check, recipe idea, and the shortcuts Journal, Recipes, Diet & fasting, Scan barcode (`#/add?scan=1` opens the camera) and Foods I like.

## Daily calorie deficit

Daily targets (on Diet & fasting) starts with a deficit slider (`rangeSlider` in `js/ui/slider.js`, with the same touch rules as the amount slider via `touchRules`: drag only from the handle, a quick tap jumps, swipes and resting fingers are ignored): 0–1,000 kcal a day below maintenance (TDEE), in 25 kcal steps. It stops where the target would drop below BMR (`maxDeficit`). While you drag, it shows the resulting calorie target and the weekly weight change (`kgPerWeek`, 7,700 kcal per kg).

On release the slider saves `profile.deficitKcal` (an optional field) and sets the goal to lose, or to maintain at 0. It then applies the new recommendation to the recommended targets (`applyRecommendation`); manual targets are kept. `recommendTargets` uses `deficitKcal` when set, otherwise the goal and weekly rate. Saving a different goal or weekly rate on Me clears `deficitKcal`.

## Open Food Facts servers

- **Barcode lookups** try `world`, then `au` (Australia), then `uk`, moving on only when a server can't be reached. A 12-digit UPC is also tried as EAN-13 with a leading 0. "Not in the database" returns null without asking more servers.
- **Name searches** ask `world` and `au` together and interleave their results, dropping duplicate barcodes, so products sold in Australia appear next to the worldwide matches. Only if both fail do they try `uk`, `us` and `de` in turn.

## Food search

`searchEveryday` (`js/foods/everyday.js`) folds case, accents and umlauts (ü, ue and u match; ß = ss), knows common English/German pairs (roll/Brötchen, chicken/Hähnchen/Geflügel, cheese/Käse, …) and accepts one or two wrong letters in longer words. Exact matches rank above near matches. The everyday list includes REWE Backwaren items (`… (REWE)`) with calories and macros from REWE's labels; typing "rewe" lists them.

Recipe ideas follow the time of day and skip meals that already have entries. If that leaves no meal before 21:00 but 500 kcal or more is still left, the current meal stays open (for example dinner after a small dinner), so the Recipes screen offers meals, not only snacks.

On Add food, when nothing saved or built-in matches (3+ letters), the online search (Open Food Facts) starts by itself after a short pause.

Regional dishes in `js/foods/common.js` come from non-US sources where possible: Bahrain Food Composition Tables (Gulf/Levant dishes), measurements of Singapore hawker meals (Yeo et al., Foods 2021), German averages and German product labels, and the Swiss food composition database (meat, fish, cheese, dairy). Fibre, sugar, saturated fat and salt are stored only where the source gives them (`null` = unknown; `extrasFor` leaves unknown nutrients out rather than zero). Search ranks foods whose own name contains the typed words (or their English/German twin) above matches on other names.

## Look (dark mode)

Blue glass from the owner's ChatGPT design (App.jsx/App.css, Nov 2026): navy gradient background with two blurred blue lights, glass cards (`.card`), Inter font, accent #48baff, protein #ff647d, carbs #39baff, fat #ffb52e, fibre #00d99a. Icons are Lucide shapes in `js/ui/icons.js`. The dashboard header shows the date, the day title with ‹ › to change day, and a round + button whose menu offers Add food and Scan barcode. Light mode keeps its own colours.

Matched to the owner's target picture: contour lines in the top-right of the background (inline SVG in `body` background), a blue rim light on every glass card, a curved light streak in the bottom-right corner of the fasting, calorie and idea cards (`::after`), a glowing gradient calorie ring (`calGrad`) with eaten/target/used rows beside it, macros in their own card with three columns and dividers, a small bar on each nutrient card, and a glowing rim on the tab bar.

Light system (owner's "Premium glass + neon" CSS, mapped to the app's classes): layered glass with a reflective top edge (`::before`), a slow light sweep on the calorie and idea cards, stronger edge lighting on the calorie card, ambient blue light behind the fasting and idea cards, a soft glow in each macro's own colour, glowing nutrient rings, contour rings and one thin light streak in the background, and a glass tab bar. Rings and bars animate in on load. The curved neon lines are real SVG (`neonEdge(kind)` in `js/ui/icons.js`), one shape per card, kept in the corners so they never cross a number. All motion stops under `prefers-reduced-motion`.

Lights, round 2: `js/ui/lights.js` wraps the fasting, calorie and idea cards (`withLights`) in a `.lit` box with a blurred blue light source behind the card (`.ambient`) and an SVG of neon lines drawn at the card's real size, running around the outside of its rounded corners (a ResizeObserver redraws them). The calorie card also gets the owner's 230px glowing corner ring, clipped to the card. Every glass surface has a thin light trail along its border (`::after`, masked to the 1px edge) and a glossy reflection across its top (`::before`). The background has flowing lines and glowing streaks (inline SVG on `body::after`). `.main` clips horizontal overflow so the outside lines never cause sideways scrolling.

Intensity pass (colours sampled from the owner's picture): near-black background (#010818 → #00030e), dark card glass (#050d21) with light only in the corners (lit top-left, blue glow bottom-right), dim edges that turn electric blue (#2a86d7 → #4fb4ff) on the lit side, blue-tinted reflections instead of white, a saturated blue bloom behind the lit cards, a cyan calorie ring with a strong bloom over a near-invisible track, saturated macro and nutrient colours (protein #f64f67, carbs #3a7fe0, fat #f9c00e, sugar #ea3b58, sat. fat #f89512, salt #16adf9) and a near-black tab bar. The lighting colours are tokens (`--lit-edge`, `--lit-edge-bright`, `--lit-corner`, `--lit-glow`, `--card-deep`).

The + button (`header()` in `js/ui/dashboard.js`): opens a solid menu anchored under it (`.dash-header .add-menu.card`, absolutely positioned; the glass rules give `.card` `position: relative`, so the more specific selector is needed). The + turns into × while open; the menu closes on a tap outside, on Escape (focus returns to the button) or when an item is chosen; keyboard opening moves focus into the menu and the arrow keys move between items. The button shrinks slightly when pressed.

One card style: every card (dashboard included) uses the Add food card surface — dark glass with a lit top-left corner and a blue glow bottom-right, a dim border with a light trail on the edges, a blue reflection, 24px corners. The per-card overrides (calorie edge, fasting edge, light sweep, macro/nutrient/shortcut backgrounds) are reset in the "One card style everywhere" block at the end of `css/app.css`. The neon lines outside the cards and the light behind them come from `lights.js`, not from the card style.

Calorie card corner (replaces the 230px ring): `drawSwoosh()` in `lights.js` draws, inside the card and behind its content, a thin cyan-white curve from 80% along the bottom edge up to 77% down the right edge, a blurred blue haze on its inner side, and a darker corner beyond it — copied from the owner's picture. No outside neon lines on that corner.

## Rearranging the dashboard

- `js/ui/drag-sort.js`: drag to reorder for touch, mouse and pen. Drag starts at once from a handle, or after a 350 ms long press anywhere on a slot (so normal scrolling still works). The slot follows the finger, a glowing bar shows where it will land (left/right for small tiles marked `data-inline`, above/below otherwise), the page auto-scrolls near the top and bottom, Escape cancels, and the click that follows a release is swallowed. Window listeners exist only while a press or drag is active. `keyMove()` gives handles arrow-key reordering.
- Dashboard edit mode (`editView()` in `dashboard.js`): opened with "Edit dashboard" at the bottom or a long press on any card. Each card shows a dashed outline, a red × (hide the card) and a blue grip (drag; arrow keys move it one place). Cards can't be used while editing (`inert`). A dashed "Add a card" card lists the hidden cards with their descriptions; tapping one puts it after the last shown card. "Done" saves and leaves; leaving the page also leaves edit mode. "Show as a list" opens the tiles page.
- Tiles page: the ↑ ↓ arrows are replaced by a grip (drag or arrow keys).
- Pure functions in `core/tiles.js`: `placeTile(layout, id, beforeId, { toEnd })`, `showTile`, `hideTile` (tested). The saved shape is unchanged.

## Water and workouts

- `js/core/activity.js` (tested in `tests/activity.test.js`): water per day in ml (2.5 L goal, 250 ml per tap, clamped 0–10 L), workout validation, totals per day, and the burn estimate kcal = MET × body weight (kg) × hours, with MET values from the Compendium of Physical Activities (Ainsworth et al., 2011; activity codes in the source). "Other" has no MET value, so the person enters the calories.
- Stored in the kv store: `water` = `{ 'YYYY-MM-DD': ml }`, `workouts` = `[{ id, date, time, type, minutes, kcal, kcalAuto }]`. Backups include kv, so both are backed up; no database migration.
- Burned calories are shown on their own and never added to the calorie budget (owner's choice). No other total depends on them.
- Dashboard: `water` and `workout` tiles (wide, on by default; people with a saved layout get them at the end, switched on). Workout page at `#/workout?date=` (new) and `#/workout?id=` (edit/delete with undo), `js/ui/workout.js`. The kcal field follows the estimate until the person types their own number; clearing it goes back to the estimate.

## Link previews

`index.html` carries Open Graph tags so a shared link shows the app icon, name and description in WhatsApp, Telegram, iMessage and others. The image is `icons/share.jpg` (512×512 JPEG, the app icon on the dark background, ~26 KB; WhatsApp ignores images over ~300 KB). `og:image` must be an absolute https URL. Messengers cache previews per URL; adding `?v=2` to a link forces a fresh preview.

## Arab dishes (full coverage, non-US sources)

The "Arab world" section of `js/foods/common.js` adds ~93 dishes and corrects 8 existing ones. Sources (all non-US): Lebanese University / WHO EMRO lab report 2021 (30 dishes, 35 sweets with serving sizes), Kuwaiti food composition tables – composite dishes 2018 (lab), Basaqr et al. 2025 (25 Saudi dishes, recipe-calculated), Egyptian street-food lab analysis (hawawshi, taameya, koshari), Ciqual 2013 (couscous, tajine, merguez), Matvaretabellen (kebab meat, pita kebab, pita falafel). Every row must add up (4/4/9 kcal per g) within 10 %; rows that didn't (barazek, halawa, one ghraiba) were left out. Fixes: chicken shawarma wrap (protein and carbs were swapped), ful medames (protein and fat swapped), meat shawarma sandwich (meat-only numbers → calculated sandwich), koshari (US app → Egyptian lab), baba ganoush and stuffed vine leaves (US → Lebanese lab), chicken machboos (ambiguous Bahrain row → Kuwaiti lab). The ingredient catalog's hummus now uses the Lebanese lab value. Fibre for these dishes is in `extras.js`. Tests check every row adds up and that key dishes are found.

Ingredient catalog (`js/suggest/catalog.js`): 76 of 97 foods now use the Swiss food composition table (BLV) or Ciqual instead of USDA; each row was checked to add up (4/4/9 kcal per g, fibre 2 kcal per g) within 10 %. The 21 still on the older mix are listed in the file header.

## Carnivore diet
- `carnivore` in `js/core/diet.js`: protein 2 g/kg, about 10 g carbs a day (the trace from eggs and dairy), fat fills the rest. `only: [meat, pork, fish, shellfish, egg, dairy]` makes the suggestion engine (`js/suggest/engine.js`) use foods with one of those flags only; seasoning (salt and pepper) is allowed. 11 animal-only recipes in `js/suggest/recipes.js` (steak and eggs, salmon in butter, lamb chops, cheeseburger patties, …).
- Day check: entries that are neither meat/animal foods nor allowed extras (offal, bone broth, tallow, water, coffee, tea, salt) and carry more than 5 kcal or 1 g carbs are flagged. Fibre target 0.

## Fresh juices
- `js/foods/juices.js`: one base juice per fruit or vegetable (per 100 ml), 28 popular mixes as % shares, `mixJuice()` for any mix. Measured juices from Ciqual 2013, the Swiss food composition database and the Philippine FCT (sugarcane). Juices no non-US table lists are estimated from the raw produce with the fibre removed (kcal − 2 × fibre), checked against measured juices (±10 %); they carry `est: true` and show * in the mixer. Unknown sugar/fibre stays null, never 0.
- All singles and mixes are in the everyday food search (250 ml glass; the ginger shot is 40 ml), with German and transliterated Arabic names.
- Juice mixer at `#/juice?date=` (`js/ui/juice.js`, linked from Add food): rows of fruit/vegetable + ml, presets fill the rows at the current total, live totals; "Add to journal" hands one drink (meal: drinks) to the entry form, with the parts in the notes.
- The generic "Orange juice" and "Apple juice" now use Swiss values (food ids unchanged).
- Search: when no food matches every word, the last word ("soup" in "carrot ginger soup") outweighs any one other word.

## Security and privacy (OWASP and GDPR)
The app is shared with friends for free; CLAUDE.md has the rules. `tests/security.test.js` guards them.
- **No third parties on start-up.** Inter is bundled (`fonts/InterVariable.woff2`, SIL OFL licence next to it); Google Fonts was removed, because loading it sends the visitor's IP address to Google.
- **Content Security Policy** (meta tag in `index.html`; GitHub Pages can't set headers): scripts only from the app itself plus cdn.jsdelivr.net (label reader); no inline scripts (the start-up safety net moved to `js/boot.js`), no eval except `wasm-unsafe-eval` for the label reader; network only to the app, `*.openfoodfacts.org` and cdn.jsdelivr.net; `object-src 'none'`, `base-uri 'self'`, `form-action 'self'`, `upgrade-insecure-requests`, `referrer: no-referrer`. Inline style attributes are allowed (`'unsafe-inline'` for styles only), as the UI sets widths and CSS variables.
- **Rendering**: all text goes in with `textContent` (`js/ui/dom.js`); no `innerHTML`, `eval` or `document.write` anywhere (tested).
- **Label reader**: Tesseract.js pinned to 5.1.1 on jsDelivr (its worker, core and language files follow that version). The first use asks for consent (kv `ocrConsent`), saying jsDelivr sees the IP address and the photo stays on the phone. Limitation: no Subresource Integrity hash, since the package couldn't be fetched to compute one; self-hosting it would remove the CDN entirely.
- **Backup import** (`validateBackup` in `js/data/store.js`): max 50 MB, plain JSON only, finite non-negative numbers, string and nesting limits, counts capped, required fields typed. A backup is untrusted input.
- **GDPR**: data stays in IndexedDB on the phone; privacy notice at `#/privacy` (what is stored, what leaves the phone and to whom: Open Food Facts, jsDelivr, GitHub Pages); export (backup) and erasure ("Delete all my data" on Me, two confirmations: clears all stores, local/session storage and the label reader's cached files).

## Android app (android/)
A small Java shell around the web app; the web files are the same as the browser version and are copied into the APK at build time.
- `MainActivity`: full-screen WebView at `https://appassets.androidplatform.net/` (`androidx.webkit.WebViewAssetLoader`), served by `LocalContent` from local files only. Camera permission for the barcode scanner, photo picker with a camera option (FileProvider, cache/photos only), back button (WebView history, then to background), other links open in the browser, file/content URL access off, cloud backup off (`allowBackup=false`, data extraction rules). The user agent gets `NutriJournalApp/<shell>`.
- Bridge: `NutriNative` via `WebViewCompat.addWebMessageListener`, limited to the app origin and main frame. Requests: `saveFile` (Android "save as" for backups; name sanitised, JSON/text only, size capped) and `appInfo`. Web side: `js/native.js`; in the app, `js/app.js` skips the service worker and the web update check.
- Updates (`Updater`, `UpdateCore`): on start and every 6 h the app reads `manifest.json` + `manifest.json.sig` from the latest GitHub release, verifies the ECDSA P-256 signature with the public key in `UpdateCore`, refuses older or equal versions, downloads `web.zip`, checks its SHA-256 from the signed manifest, unpacks with zip-slip and size limits, checks the unpacked `version.json`, and marks it ready. It becomes active on the next start, or when the app returns after 10 minutes away (never mid-typing). If the manifest's `apk.shell` is higher than the app's `shell-version.txt`, the app offers the new APK (at most once a day).
- Every release must bump `version.json` (and the service worker cache name): installed apps only take a web bundle whose version is newer than theirs.
- Bump `android/shell-version.txt` when the Android code changes; web bundles carry `minShell` = that number, so older apps stop taking web updates that need the new shell and get the APK offer instead.
- Build: `.github/workflows/android.yml`. Every push runs the web tests, the Android unit tests (`UpdateCoreTest`) and builds the APK and checks its contents. On main, with the `RELEASE_KEYS` secret (base64 .tgz: `keystore.p12`, `keystore-pass.txt`, `update-key.pem`), it signs the APK, signs the update manifest, verifies it against the key in the app and publishes release `build-<run>`. Keys never go in the repository (`.gitignore` blocks key files).
- Install link: https://github.com/RyguyDesign/Nutri-journal/releases/latest (file nutri-journal-<version>.apk, e.g. nutri-journal-1.2.8.apk; version = 1.<shell>.<build>)

## Home-screen widget (shell 2)
- `NutriWidget` (AppWidgetProvider, not exported): calories left / over with a bar, protein eaten / target, water with a "+250 ml" button. 4×2, resizable. Tapping elsewhere opens the app.
- Data: the widget can't read IndexedDB, so `js/widget.js` sends a summary (`widgetData`: date, kcal, targets, protein, water) after every store change, on start and when the app resumes. The shell validates and keeps it in SharedPreferences.
- Water button: taps are queued in the shell (`pendingWater`, with ids) and shown on the widget at once; the app adds them to the journal on its next run and confirms them (`ackWater`), so a tap is never lost or counted twice. On a new day the widget shows an empty day until the app sends new numbers (refresh every 30 min).
- Older shells (1) answer "unknown request"; the web side ignores that.

## Manual update check (shell 3)
- Me → App (Android app only): version, "updated" date of the app files, and "Check for updates". Bridge: `checkUpdates` (runs the same signed check as on start; answers with a newer APK and/or downloaded app files), `applyUpdate` (switch to downloaded files now and reload), `openApk` (opens only this repo's release links in the browser). The automatic pop-up still appears at most once a day; the button works any time.
