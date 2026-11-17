# Drag-and-drop cards Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Reorder dashboard cards by long-press drag, swap on drop, order saved per orientation.

**Architecture:** Pure helpers in a new `CardOrder.kt` (order apply, swap, persistence string codec). `Dashboard` holds the order per orientation and a drag state; each card gets a drag modifier that moves it with a `graphicsLayer` translation and reports the target cell.

**Tech Stack:** Kotlin, Jetpack Compose, JUnit4 (`libs.junit`), SharedPreferences.

**Spec:** `docs/superpowers/specs/2026-11-18-drag-drop-cards-design.md`

## Global Constraints
- Package `tech.gdservices.hwt4bl3tm0n`, sources in `app/src/main/java/tech/gdservices/hwt4bl3tm0n/`, tests in `app/src/test/java/tech/gdservices/hwt4bl3tm0n/`.
- Build: `JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug :app:testDebugUnitTest` (JDK 17, SDK 35).
- No per-frame allocation; per-frame draws sit in their own empty `graphicsLayer {}`; do not capture the newest `card` in cached layers.
- Match surrounding code style and comment density. Do not commit `local.properties`, `build/`, `.gradle/`, `.idea/`, `.kotlin/`.

## Review Focus
- Saved order holds an id no longer present: ignored for display, kept in the saved list.
- New metric not in saved order: goes last, source order among new ones.
- Empty saved string: source order, no empty-id entry.
- Swap with an id not in the list: no-op.
- Rotation mid-session: the other orientation's order loads; a drag in progress is cancelled.

---

### Task 1: Order helpers and persistence codec

**Files:**
- Create: `app/src/main/java/tech/gdservices/hwt4bl3tm0n/CardOrder.kt`
- Test: `app/src/test/java/tech/gdservices/hwt4bl3tm0n/CardOrderTest.kt`

**Interfaces:**
- Produces:
  - `internal fun orderCards(cards: List<Card>, order: List<String>): List<Card>` — cards whose id is in `order` first, in `order` sequence; the rest after, in input order.
  - `internal fun swapIds(order: List<String>, shown: List<String>, a: Int, b: Int): List<String>` — `shown` is the displayed id sequence; returns the saved list with the displayed positions `a` and `b` swapped: result is `shown` with `a`,`b` swapped, followed by saved ids absent from `shown`. Out-of-range or equal indices return `order` unchanged.
  - `internal fun encodeOrder(order: List<String>): String` (comma-joined) and `internal fun decodeOrder(s: String?): List<String>` (null or blank gives empty list, no empty entries).

- [ ] **Step 1: Write failing tests** in `CardOrderTest.kt` (build `Card`s with a minimal helper like the one in `DashboardTest.kt`): `orderCards` reorders by saved ids; unknown ids go last in input order; stale saved ids ignored; empty order keeps input. `swapIds` swaps displayed positions 0 and 2 of `[a,b,c]` giving `[c,b,a]`; keeps stale ids (`order=[x,a,b]`, `shown=[a,b]`, swap 0,1 gives `[b,a,x]`); out-of-range index returns `order`. `decodeOrder(null)`, `decodeOrder("")` are empty; `decodeOrder(encodeOrder(listOf("a","b")))` equals `["a","b"]`.
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests '*CardOrderTest'`. Expected: FAIL, unresolved reference.
- [ ] **Step 3: Implement** the four functions in `CardOrder.kt`. `orderCards` uses `sortedBy` on index in `order` with `Int.MAX_VALUE` for missing (stable sort keeps input order).
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat: add card order helpers`.

### Task 2: Drag gesture in Dashboard

**Files:**
- Modify: `app/src/main/java/tech/gdservices/hwt4bl3tm0n/MainActivity.kt` (`Dashboard`, `MetricCard` call site)

**Interfaces:**
- Consumes: `orderCards`, `swapIds`, `encodeOrder`, `decodeOrder` from Task 1.
- Produces: no new public API.

- [ ] **Step 1: Order state.** In `Dashboard`, read SharedPreferences (`"dashboard"`, key `"order_landscape"` / `"order_portrait"`) into `var order by remember(landscape) { mutableStateOf(decodeOrder(...)) }`. Display `val shown = orderCards(cards, order)`; use `shown` in the grid instead of `cards`.
- [ ] **Step 2: Drag state.** Non-state `Array<Rect>` of card bounds in root coordinates (filled by `onGloballyPositioned` per slot index), `var dragIndex by remember(landscape) { mutableIntStateOf(-1) }`, `var target` likewise (-1 = none), offset held in a `mutableStateOf(Offset.Zero)` read only inside the dragged card's `graphicsLayer {}` lambda.
- [ ] **Step 3: Gesture.** Per card `Modifier.pointerInput(i) { detectDragGesturesAfterLongPress(onDragStart, onDrag = { change, delta -> change.consume(); offset += delta; target = index of the bounds containing the dragged centre (-1 if none or an empty cell) }, onDragEnd, onDragCancel) }`. Dragged card: `graphicsLayer { translationX/Y = offset; scaleX = scaleY = 1.05f }` plus `zIndex(1f)`; target card: `Modifier.border(2.dp, outline color)` only when `i == target`. On end: if `target >= 0 && target != dragIndex`, `order = swapIds(order, shown.map { it.metric.id }, dragIndex, target)` and save with `encodeOrder`; always reset drag state.
- [ ] **Step 4: Tap isolation.** Verify on device/emulator that a long-press release without a swap does not cycle `mode`; if the root `clickable` fires, consume the up event in the drag detector.
- [ ] **Step 5: Build and test.** Run the Gradle command from Global Constraints in a visible terminal tab, teed to a log; watch with a grep for `BUILD SUCCESSFUL|FAILED|error:`. Expected: `BUILD SUCCESSFUL`, all tests pass.
- [ ] **Step 6: Manual check.** Long-press and drag card onto another: swap; drop on empty cell: snaps back; rotate: other orientation's order; kill and relaunch: order kept; short tap cycles mode; no chart stutter while dragging.
- [ ] **Step 7: Commit** `feat: drag and drop cards`.
